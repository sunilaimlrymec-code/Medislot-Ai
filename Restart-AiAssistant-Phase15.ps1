[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$root = $PSScriptRoot
$sourceJar = Join-Path $root 'ai-assistant-service\target\ai-assistant-service-1.0.0-SNAPSHOT-phase15.jar'
$targetJar = Join-Path $root 'ai-assistant-service\target\ai-assistant-service-1.0.0-SNAPSHOT.jar'
$backupJar = Join-Path $root 'ai-assistant-service\target\ai-assistant-service-1.0.0-SNAPSHOT.phase15-backup.jar'

function Assert-Phase15ExecutableJar([string] $path) {
    $archive = [IO.Compression.ZipFile]::OpenRead($path)
    try {
        $manifestEntry = $archive.GetEntry('META-INF/MANIFEST.MF')
        if (!$manifestEntry) { throw 'JAR manifest is missing.' }
        $reader = [IO.StreamReader]::new($manifestEntry.Open())
        try { $manifest = $reader.ReadToEnd() } finally { $reader.Dispose() }
        if ($manifest -notmatch '(?m)^Main-Class: org\.springframework\.boot\.loader\.launch\.JarLauncher') {
            throw 'JAR is not an executable Spring Boot JAR.'
        }
        if (!$archive.GetEntry('BOOT-INF/classes/com/medislot/ai/service/HealthcareIntent.class')) {
            throw 'Phase 15 routing class is missing.'
        }
    } finally { $archive.Dispose() }
}

function Get-8086ListenerPids {
    @(
        netstat -ano -p tcp | ForEach-Object {
            if ($_ -match '^\s*TCP\s+127\.0\.0\.1:8086\s+.*LISTENING\s+(\d+)\s*$') { [int]$Matches[1] }
        } | Sort-Object -Unique
    )
}

function ConvertFrom-MaskedSecret([Security.SecureString] $secret) {
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
}

if (!(Test-Path -LiteralPath $sourceJar -PathType Leaf)) { throw 'Tested Phase 15 JAR is missing.' }
if (!(Test-Path -LiteralPath $backupJar -PathType Leaf)) { throw 'Verified Phase 15 executable backup is missing.' }
Assert-Phase15ExecutableJar $sourceJar
Assert-Phase15ExecutableJar $backupJar
if ((Get-FileHash -Algorithm SHA256 $sourceJar).Hash -ne (Get-FileHash -Algorithm SHA256 $backupJar).Hash) {
    throw 'The Phase 15 backup does not match the tested executable.'
}

$jwtSecure = $null
$geminiSecure = $null
$jwtText = $null
$geminiText = $null
$previousEnvironment = @{
    JWT_SIGNING_KEY = $env:JWT_SIGNING_KEY
    GEMINI_API_KEY = $env:GEMINI_API_KEY
    MEDISLOT_RAG_ENABLED = $env:MEDISLOT_RAG_ENABLED
    MEDISLOT_RAG_COLLECTION = $env:MEDISLOT_RAG_COLLECTION
    MCP_SERVER_URL = $env:MCP_SERVER_URL
    PATIENT_SERVICE_URL = $env:PATIENT_SERVICE_URL
}

try {
    $jwtSecure = Read-Host 'Existing JWT signing key (masked)' -AsSecureString
    $geminiSecure = Read-Host 'Existing Gemini API key (masked)' -AsSecureString
    $jwtText = ConvertFrom-MaskedSecret $jwtSecure
    $geminiText = ConvertFrom-MaskedSecret $geminiSecure
    if ([string]::IsNullOrWhiteSpace($jwtText) -or [string]::IsNullOrWhiteSpace($geminiText)) {
        throw 'A required existing key was empty; the running service was not stopped.'
    }

    $listenerPids = Get-8086ListenerPids
    if ($listenerPids.Count -ne 1) { throw 'Expected exactly one listener on 127.0.0.1:8086; no process was stopped.' }
    $oldPid = $listenerPids[0]
    $oldProcess = Get-Process -Id $oldPid -ErrorAction Stop
    if ($oldProcess.ProcessName -ne 'java') { throw 'The 8086 listener is not the expected Java service.' }

    Write-Host "Stopping only AI Assistant PID $oldPid."
    Stop-Process -Id $oldPid -ErrorAction Stop
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        if (!(Get-Process -Id $oldPid -ErrorAction SilentlyContinue)) { break }
        Start-Sleep -Milliseconds 500
    }
    if (Get-Process -Id $oldPid -ErrorAction SilentlyContinue) { throw 'AI Assistant did not stop; no other service was touched.' }
    if ((Get-8086ListenerPids).Count) { throw 'Port 8086 is still occupied; the launcher JAR was not replaced.' }

    Copy-Item -LiteralPath $sourceJar -Destination $targetJar -Force
    if ((Get-FileHash -Algorithm SHA256 $sourceJar).Hash -ne (Get-FileHash -Algorithm SHA256 $targetJar).Hash) {
        throw 'Standard launcher JAR hash does not match the tested executable.'
    }
    Assert-Phase15ExecutableJar $targetJar
    Write-Host 'Standard launcher path verified as the Phase 15 executable JAR.'

    $env:JWT_SIGNING_KEY = $jwtText
    $env:GEMINI_API_KEY = $geminiText
    $env:MEDISLOT_RAG_ENABLED = 'true'
    $env:MEDISLOT_RAG_COLLECTION = 'medislot_knowledge_base'
    $env:MCP_SERVER_URL = 'http://127.0.0.1:8085/mcp'
    $env:PATIENT_SERVICE_URL = 'http://127.0.0.1:8081'

    $java = 'C:\Program Files\Java\jdk-25.0.2\bin\java.exe'
    if (!(Test-Path -LiteralPath $java)) { $java = (Get-Command java.exe -ErrorAction Stop).Source }
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $stdout = Join-Path $root ".local-kafka\ai-assistant-phase15-$stamp.stdout.log"
    $stderr = Join-Path $root ".local-kafka\ai-assistant-phase15-$stamp.stderr.log"
    $arguments = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port=8086 --spring.flyway.enabled=false --spring.sql.init.mode=never --logging.level.root=INFO' -f $targetJar
    $started = Start-Process -FilePath $java -ArgumentList $arguments -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr
} finally {
    $env:JWT_SIGNING_KEY = $previousEnvironment.JWT_SIGNING_KEY
    $env:GEMINI_API_KEY = $previousEnvironment.GEMINI_API_KEY
    $env:MEDISLOT_RAG_ENABLED = $previousEnvironment.MEDISLOT_RAG_ENABLED
    $env:MEDISLOT_RAG_COLLECTION = $previousEnvironment.MEDISLOT_RAG_COLLECTION
    $env:MCP_SERVER_URL = $previousEnvironment.MCP_SERVER_URL
    $env:PATIENT_SERVICE_URL = $previousEnvironment.PATIENT_SERVICE_URL
    $jwtText = $null
    $geminiText = $null
    if ($jwtSecure) { $jwtSecure.Dispose() }
    if ($geminiSecure) { $geminiSecure.Dispose() }
}

$healthy = $false
for ($attempt = 0; $attempt -lt 60; $attempt++) {
    if ($started.HasExited) { break }
    try {
        $response = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 'http://127.0.0.1:8086/actuator/health'
        if ($response.StatusCode -eq 200) { $healthy = $true; break }
    } catch { }
    Start-Sleep -Seconds 1
}
if (!$healthy) { throw "AI Assistant did not reach HTTP 200. Inspect logs: $stdout and $stderr" }

Write-Host "PASS: AI Assistant PID $($started.Id) returned HTTP 200. Other services were not restarted."
