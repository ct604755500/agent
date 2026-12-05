param(
    [Parameter(Mandatory)][uri]$BaseUrl,
    [Parameter(Mandatory)][pscredential]$Credential,
    [string]$EmbeddingModelId
)

$ErrorActionPreference = 'Stop'
if ($BaseUrl.Scheme -notin @('http','https') -or !$BaseUrl.Host -or
    $BaseUrl.UserInfo -or $BaseUrl.Query -or $BaseUrl.Fragment) {
    throw 'BaseUrl 必须为不含凭据、查询参数和片段的 HTTP(S) 地址'
}

$project = Split-Path -Parent $PSScriptRoot
$samplePath = Join-Path $project 'docs/weknora/complaint-policies-sample.json'
$policies = @(Get-Content -Raw -Encoding UTF8 -LiteralPath $samplePath | ConvertFrom-Json)
$api = $BaseUrl.AbsoluteUri.TrimEnd('/')
if (!$api.EndsWith('/api/v1')) { $api += '/api/v1' }

function Invoke-WeKnora([string]$method, [string]$path, [hashtable]$headers, $body = $null) {
    $parameters = @{
        Uri = $api + $path
        Method = $method
        Headers = $headers
        TimeoutSec = 15
        MaximumRedirection = 0
        ErrorAction = 'Stop'
    }
    if ($null -ne $body) {
        $parameters.ContentType = 'application/json; charset=utf-8'
        $parameters.Body = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject $body -Depth 10 -Compress))
    }
    try { $response = Invoke-RestMethod @parameters }
    catch {
        $http = $_.Exception.Response
        if ($null -ne $http) { throw "WeKnora $method $path 返回 HTTP $([int]$http.StatusCode)" }
        throw "WeKnora $method $path 无法连接或请求超时"
    }
    if ($response.success -eq $false) { throw "WeKnora $method $path 未成功" }
    return $response
}

$login = Invoke-WeKnora POST '/auth/login' @{} @{
    email = $Credential.UserName
    password = $Credential.GetNetworkCredential().Password
}
if (!$login.token) { throw '登录响应没有访问令牌' }
$auth = @{ Authorization = "Bearer $($login.token)" }
$tenantId = $login.active_tenant.id
if (!$tenantId -and $login.tenant) { $tenantId = $login.tenant.id }
if (!$tenantId -and $login.user) { $tenantId = $login.user.tenant_id }
if (!$tenantId) { throw '登录账号尚未选择工作空间' }

$kbName = '投诉助手·规范学习示例'
$description = 'complaint-agent-assistant 示例规范，供联调使用。'
$existing = @((Invoke-WeKnora GET '/knowledge-bases' $auth).data | Where-Object name -EQ $kbName)
if ($existing.Count -gt 1 -or ($existing.Count -eq 1 -and $existing[0].description -ne $description)) {
    throw '已有同名知识库，无法确认它属于本导入任务'
}
if ($existing.Count -eq 1) {
    $kb = $existing[0]
} else {
    $models = @((Invoke-WeKnora GET '/models' $auth).data | Where-Object {
        $_.type -eq 'Embedding' -and $_.status -ne 'inactive'
    })
    if ($EmbeddingModelId) {
        $selected = @($models | Where-Object id -EQ $EmbeddingModelId)
    } else {
        $selected = @($models | Where-Object is_default -EQ $true)
        if ($selected.Count -eq 0 -and $models.Count -eq 1) { $selected = $models }
    }
    if ($selected.Count -ne 1) {
        throw '没有唯一可用的 Embedding 模型。请先为工作空间配置向量模型，或指定 -EmbeddingModelId'
    }
    $kb = (Invoke-WeKnora POST '/knowledge-bases' $auth @{
        name = $kbName
        description = $description
        type = 'document'
        embedding_model_id = $selected[0].id
        chunking_config = @{ strategy = 'heading'; chunk_size = 512; chunk_overlap = 0 }
    }).data
}
if (!$kb.id) { throw '知识库响应没有 ID' }

$documentsPath = "/knowledge-bases/$($kb.id)/knowledge"
$documents = @((Invoke-WeKnora GET ($documentsPath + '?page=1&page_size=50') $auth).data)
$expected = @{}
foreach ($policy in $policies) {
    $title = '{0}【{1}|{2}|{3}】' -f $policy.title,$policy.documentId,$policy.version,$policy.section
    $matches = @($documents | Where-Object title -EQ $title)
    if ($matches.Count -gt 1) { throw "存在重复示例条款 $($policy.documentId)" }
    if ($matches.Count -eq 1) {
        $document = $matches[0]
    } else {
        $line = [string][char]10
        $document = (Invoke-WeKnora POST ($documentsPath + '/manual') $auth @{
            title = $title
            content = "## 条款 $($policy.section)$line$line" + $policy.excerpt
            status = 'publish'
            process_config = @{ summary_enabled = $false }
        }).data
    }
    if (!$document.id) { throw "创建条款 $($policy.documentId) 后未取得知识 ID" }
    $expected[$policy.documentId] = $document.id
}

$completed = $false
for ($attempt = 0; $attempt -lt 25; $attempt++) {
    $current = @((Invoke-WeKnora GET ($documentsPath + '?page=1&page_size=50') $auth).data |
        Where-Object { $expected.Values -contains $_.id })
    if (@($current | Where-Object parse_status -EQ 'failed').Count -gt 0) {
        throw "知识库 $($kb.id) 有示例条款解析失败，请查看 WeKnora 的解析结果"
    }
    if (@($current | Where-Object parse_status -EQ 'completed').Count -eq $policies.Count) {
        $completed = $true
        break
    }
    Start-Sleep -Seconds 2
}
if (!$completed) { throw "知识库 $($kb.id) 尚在索引，重跑脚本可继续检查" }

$local = Join-Path $project '.local'
[void][IO.Directory]::CreateDirectory($local)
$connectionFile = Join-Path $local 'weknora-sample.clixml'
$connection = $null
if (Test-Path -LiteralPath $connectionFile) {
    $saved = Import-Clixml -LiteralPath $connectionFile
    if ($saved.BaseUrl -eq $api -and $saved.KnowledgeBaseId -eq $kb.id) { $connection = $saved }
}
if (!$connection) {
    $createdKey = (Invoke-WeKnora POST "/tenants/$tenantId/api-keys" $auth @{
        name = 'complaint-assistant-sample-retrieve'
        full_access = $false
        knowledge_base_ids = @($kb.id)
        capabilities = @('retrieve')
    }).data
    $plainKey = if ($createdKey.token) { $createdKey.token } else { $createdKey.api_key }
    if (!$plainKey) { throw '创建只读 API Key 后未取得凭据' }
    $connection = [pscustomobject]@{
        BaseUrl = $api
        KnowledgeBaseId = $kb.id
        ApiKeyId = $createdKey.id
        ApiKey = ConvertTo-SecureString -String $plainKey -AsPlainText -Force
    }
    $connection | Export-Clixml -LiteralPath $connectionFile
}

$key = [pscredential]::new('weknora-api', $connection.ApiKey).GetNetworkCredential().Password
$searches = [ordered]@{ 'DEMO-INSTALL' = '安装漏水 售后'; 'DEMO-FOLLOWUP' = '进度反馈 投诉催办'; 'DEMO-MISSING' = '投诉信息不足 核验补充' }
foreach ($policy in $policies) {
    $hits = (Invoke-WeKnora POST '/knowledge-search' @{ 'X-API-Key' = $key } @{
        query = $searches[$policy.documentId]
        knowledge_base_ids = @($kb.id)
    }).data
    $matching = @($hits | Where-Object {
        $_.knowledge_id -eq $expected[$policy.documentId] -and
        $_.content -and $_.content.Contains($policy.excerpt)
    })
    if ($matching.Count -eq 0) { throw "检索未返回条款 $($policy.documentId) 的完整正文" }
}

[pscustomobject]@{
    KnowledgeBaseId = $kb.id
    KnowledgeBaseName = $kb.name
    VerifiedPolicyCount = $policies.Count
    ConnectionFile = $connectionFile
}
