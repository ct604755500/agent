param(
    [string[]]$Goals = @('clean', 'verify'),
    [switch]$Integration,
    [string]$ProxyUri = ''
)
$ErrorActionPreference = 'Stop'
$taskProject = Split-Path -Parent $PSScriptRoot
$taskLocal = Join-Path $taskProject '.local'
New-Item -ItemType Directory -Path $taskLocal -Force | Out-Null
[xml]$taskSettings = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'maven-central-settings.xml')
$taskNs = $taskSettings.DocumentElement.NamespaceURI

# 仅复用全局设置中的本地仓库路径；不复制服务器密码或镜像。
$taskMavenCommand = Get-Command mvn -ErrorAction Stop
$taskMavenHome = Split-Path -Parent (Split-Path -Parent $taskMavenCommand.Source)
$taskGlobalSettings = Join-Path $taskMavenHome 'conf/settings.xml'
if (Test-Path -LiteralPath $taskGlobalSettings) {
    [xml]$taskGlobal = Get-Content -LiteralPath $taskGlobalSettings
    $taskRepo = [string]$taskGlobal.settings.localRepository
    if (-not [string]::IsNullOrWhiteSpace($taskRepo)) {
        $taskRepoNode = $taskSettings.CreateElement('localRepository', $taskNs)
        $taskRepoNode.InnerText = $taskRepo
        [void]$taskSettings.DocumentElement.AppendChild($taskRepoNode)
    }
}
if ([string]::IsNullOrWhiteSpace($ProxyUri)) {
    $taskCentral = [Uri]'https://repo.maven.apache.org/maven2/'
    $taskDetectedProxy = [Net.WebRequest]::DefaultWebProxy.GetProxy($taskCentral)
    if ($taskDetectedProxy -ne $taskCentral) { $ProxyUri = $taskDetectedProxy.AbsoluteUri }
}
if (-not [string]::IsNullOrWhiteSpace($ProxyUri)) {
    $taskUri = [Uri]$ProxyUri
    if ($taskUri.Scheme -ne 'http' -or $taskUri.UserInfo) { throw 'ProxyUri currently supports an HTTP proxy without embedded credentials.' }
    $taskProxies = $taskSettings.CreateElement('proxies', $taskNs)
    $taskProxy = $taskSettings.CreateElement('proxy', $taskNs)
    foreach ($taskPair in @(@('id','local-build-proxy'),@('active','true'),@('protocol','http'),@('host',$taskUri.Host),@('port',[string]$taskUri.Port),@('nonProxyHosts','localhost|127.0.0.1'))) {
        $taskNode = $taskSettings.CreateElement($taskPair[0], $taskNs)
        $taskNode.InnerText = $taskPair[1]
        [void]$taskProxy.AppendChild($taskNode)
    }
    [void]$taskProxies.AppendChild($taskProxy)
    [void]$taskSettings.DocumentElement.AppendChild($taskProxies)
}
$taskSettingsPath = Join-Path $taskLocal 'maven-settings.xml'
$taskSettings.Save($taskSettingsPath)
$taskArguments = @('-B', '-gs', $taskSettingsPath, '-s', $taskSettingsPath, '-Dmaven.wagon.http.connectionTimeout=10000', '-Dmaven.wagon.http.readTimeout=30000') + $Goals
if ($Integration) { $taskArguments += '-Pintegration' }
Push-Location $taskProject
try { & mvn @taskArguments; $taskExit = $LASTEXITCODE } finally { Pop-Location }
exit $taskExit
