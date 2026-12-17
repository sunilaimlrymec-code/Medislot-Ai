[CmdletBinding()]
param(
    [ValidateSet('medislot_knowledge_base')]
    [string] $Collection = 'medislot_knowledge_base'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$name = 'medislot-qdrant'
$image = 'qdrant/qdrant:v1.18.3'
$volume = 'medislot-qdrant-storage'
$engine = 'npipe:////./pipe/dockerDesktopLinuxEngine'
$docker = @(
    "$env:LOCALAPPDATA\Programs\DockerDesktop\resources\bin\docker.exe"
    "$env:ProgramFiles\Docker\Docker\resources\bin\docker.exe"
    (Get-Command docker.exe -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source)
) | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
if (!$docker) { throw 'Install Docker Desktop with the WSL 2 backend first.' }
if (![IO.Directory]::GetFiles('\\.\pipe\').Contains('\\.\pipe\dockerDesktopLinuxEngine')) {
    & $docker desktop start --timeout 150
    if ($LASTEXITCODE -ne 0) { throw 'Start Docker Desktop in Linux containers mode.' }
}

function Invoke-LocalDocker {
    # Existing PowerShell sessions may predate Docker Desktop's PATH update.
    $originalPath = $env:Path
    try {
        $env:Path = "$(Split-Path -Parent $docker);$originalPath"
        & $docker --host $engine @args
        if ($LASTEXITCODE -ne 0) { throw "Docker $($args[0]) failed." }
    } finally {
        $env:Path = $originalPath
    }
}

function Assert-QdrantSettings($container) {
    if ($container.Config.Image -cne $image -or $container.Config.Labels.'medislot.component' -cne 'qdrant') {
        throw 'Container name already in use by a different configuration.'
    }
    $mount = @($container.Mounts | Where-Object Destination -eq '/qdrant/storage')
    if ($mount.Count -ne 1 -or $mount[0].Type -ne 'volume' -or $mount[0].Name -cne $volume) {
        throw 'Unexpected Qdrant storage. No volume was replaced.'
    }
    $bindings = $container.HostConfig.PortBindings
    if ($container.HostConfig.NetworkMode -ne 'bridge' -or $container.HostConfig.PublishAllPorts -or
        @($bindings.PSObject.Properties).Count -ne 2) { throw 'Unexpected Qdrant network configuration.' }
    foreach ($port in 6333,6334) {
        $bound = @($bindings."$port/tcp")
        if ($bound.Count -ne 1 -or $bound[0].HostIp -ne '127.0.0.1' -or $bound[0].HostPort -ne "$port") {
            throw 'Qdrant must publish only to 127.0.0.1.'
        }
    }
}

$existing = Invoke-LocalDocker container ls -a --filter "name=^/$name$" --format '{{.Names}}'
if (!$existing) {
    $null = Invoke-LocalDocker container create --name $name --label medislot.component=qdrant --network bridge `
        --publish 127.0.0.1:6333:6333 --publish 127.0.0.1:6334:6334 `
        --mount "type=volume,source=$volume,target=/qdrant/storage" `
        --env QDRANT__TELEMETRY_DISABLED=true $image
}
$container = (Invoke-LocalDocker container inspect $name | ConvertFrom-Json)[0]
Assert-QdrantSettings $container
$started = !$container.State.Running
if ($started) {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($listeners | Where-Object { $_.Port -in 6333,6334 }) { throw 'Ports 6333 and 6334 must be free.' }
    $null = Invoke-LocalDocker container start $name
}

$handler = [Net.Http.HttpClientHandler]::new()
$handler.UseProxy = $false
$handler.AllowAutoRedirect = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.BaseAddress = [Uri]'http://127.0.0.1:6333/'
$http.Timeout = [TimeSpan]::FromSeconds(5)
try {
    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        try {
            $response = $http.GetAsync('readyz').GetAwaiter().GetResult()
            $ready = $response.IsSuccessStatusCode
            $response.Dispose()
        } catch [Net.Http.HttpRequestException] { $ready = $false }
        if ($ready) { break }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw 'Local Qdrant did not become ready.' }
    $null = $http.GetStringAsync('healthz').GetAwaiter().GetResult()
    $version = ($http.GetStringAsync('/').GetAwaiter().GetResult() | ConvertFrom-Json).version
    if ($version -ne '1.18.3') { throw 'Unexpected Qdrant server version.' }
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    foreach ($port in 6333,6334) {
        $bound = @($listeners | Where-Object Port -eq $port)
        if ($bound.Count -ne 1 -or $bound[0].Address.ToString() -ne '127.0.0.1') {
            throw 'Expected loopback-only Qdrant listeners.'
        }
    }
    $path = "collections/$Collection"
    $response = $http.GetAsync($path).GetAwaiter().GetResult()
    if ([int]$response.StatusCode -eq 404) {
        $body = [Net.Http.StringContent]::new('{"vectors":{"size":768,"distance":"Cosine"}}',
            [Text.Encoding]::UTF8, 'application/json')
        $null = $http.PutAsync($path, $body).GetAwaiter().GetResult().EnsureSuccessStatusCode()
    } else {
        $null = $response.EnsureSuccessStatusCode()
    }
    $details = $http.GetStringAsync($path).GetAwaiter().GetResult() | ConvertFrom-Json
    $vectors = $details.result.config.params.vectors
    if ($vectors.size -ne 768 -or $vectors.distance -ne 'Cosine') {
        throw 'Expected 768-dimensional cosine vectors. No existing schema was changed.'
    }
    Write-Host "Qdrant $version healthy on 127.0.0.1:6333 and 6334. Verified $Collection (768, Cosine)."
} catch {
    if ($started) { $null = Invoke-LocalDocker container stop $name }
    throw
} finally {
    $http.Dispose()
}
