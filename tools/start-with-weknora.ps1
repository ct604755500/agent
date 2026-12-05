param(
    [string]$JavaCommand = 'java',
    [Parameter(ValueFromRemainingArguments)][string[]]$ApplicationArgs
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$profile = Join-Path $project '.local/weknora-sample.clixml'
$agentJar = Join-Path $project 'target/complaint-agent-assistant-0.1.0-SNAPSHOT.jar'
if (!(Test-Path -LiteralPath $profile)) { throw '本地缺少 WeKnora 连接配置，请先运行示例导入脚本' }
if (!(Test-Path -LiteralPath $agentJar)) { throw '缺少投诉助手 JAR，请先构建项目' }

$settings = Import-Clixml -LiteralPath $profile
$env:WEKNORA_ENABLED = 'true'
$env:WEKNORA_BASE_URL = $settings.BaseUrl
$env:WEKNORA_KNOWLEDGE_BASE_ID = $settings.KnowledgeBaseId
$env:WEKNORA_API_KEY = [pscredential]::new('weknora-api', $settings.ApiKey).GetNetworkCredential().Password

# 本地凭据随启动脚本加载。环境变量可显式覆盖虚拟机地址或关闭此功能。
$openVikingProfile = Join-Path $project '.local/openviking.clixml'
if (Test-Path -LiteralPath $openVikingProfile) {
    if (!$env:OPENVIKING_ENABLED) { $env:OPENVIKING_ENABLED = 'true' }
    if ($env:OPENVIKING_ENABLED -eq 'true' -and !$env:OPENVIKING_API_KEY) {
        $openVikingSecret = Import-Clixml -LiteralPath $openVikingProfile
        $env:OPENVIKING_API_KEY = [pscredential]::new('openviking-user', $openVikingSecret).GetNetworkCredential().Password
        $loadedOpenVikingKey = $true
    }
}

$postgresProfile = Join-Path $project '.local/postgres.clixml'
if (!$env:SPRING_DATASOURCE_PASSWORD -and (Test-Path -LiteralPath $postgresProfile)) {
    $database = Import-Clixml -LiteralPath $postgresProfile
    if (!$env:SPRING_DATASOURCE_URL -or $env:SPRING_DATASOURCE_URL -eq $database.Url) {
        $env:SPRING_DATASOURCE_PASSWORD = [pscredential]::new($database.Username, $database.Password).GetNetworkCredential().Password
        $loadedPostgresPassword = $true
    }
}

Push-Location $project
try {
    & $JavaCommand -jar $agentJar @ApplicationArgs
    $code = $LASTEXITCODE
} finally {
    Pop-Location
    if ($loadedOpenVikingKey) { Remove-Item Env:OPENVIKING_API_KEY }
    if ($loadedPostgresPassword) { Remove-Item Env:SPRING_DATASOURCE_PASSWORD }
}
exit $code
