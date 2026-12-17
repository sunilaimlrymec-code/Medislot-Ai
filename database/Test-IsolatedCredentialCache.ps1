Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

function Assert-CacheTest([bool] $condition, [string] $message) {
    if (!$condition) { throw $message }
}

$serverUuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$account = @{ User='medislot_p6_patient'; Schema='medislot_phase6_patient' }
$otherAccount = @{ User='medislot_p7_billing'; Schema='medislot_phase7_billing' }
$productionPath = Get-IsolatedCredentialPath $serverUuid 3307 $account
$otherPath = Get-IsolatedCredentialPath $serverUuid 3307 $otherAccount
Assert-CacheTest ($productionPath -cne $otherPath -and $productionPath.EndsWith("$serverUuid\3307\medislot_p6_patient@127.0.0.1.dpapi")) 'Cache path is not scoped.'
foreach ($port in 3306,3308) {
    $rejected = $false
    try { $null = Get-IsolatedCredentialPath $serverUuid $port $account } catch { $rejected = $true }
    Assert-CacheTest $rejected 'Unexpected MySQL port was accepted.'
}
$rejected = $false
try { $null = Get-IsolatedCredentialPath $serverUuid 3307 @{ User='root'; Schema='mysql' } } catch { $rejected = $true }
Assert-CacheTest $rejected 'Root was eligible for caching.'

# Isolate the actual DPAPI file from the production cache. The probes are public configuration values.
$script:testFile = Join-Path ([IO.Path]::GetTempPath()) "medislot-dpapi-test-$PID.dpapi"
Assert-CacheTest (!(Test-Path -LiteralPath $script:testFile)) 'Test file already exists.'
$script:scopeCheck = (Get-Command Get-IsolatedCredentialPath).ScriptBlock
function Get-IsolatedCredentialPath([string] $serverUuid, [int] $port, $account) {
    $null = & $script:scopeCheck $serverUuid $port $account
    return $script:testFile
}

$script:promptCount = 0
$script:checkCount = 0
$script:rejectOnce = $false
$script:denyGrant = $false
$script:disableTls = $false
$script:probe = '3307'
function Read-MySqlPassword([string] $username) {
    $script:promptCount++
    ConvertTo-SecureString $script:probe -AsPlainText -Force
}
function Invoke-MySqlQuery([string] $client, [string] $connection, [Security.SecureString] $secret, [string] $statement) {
    $script:checkCount++
    Assert-CacheTest ($connection.Contains('--host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED') -and
        $statement.Contains('START TRANSACTION READ ONLY') -and $statement.Contains('SHOW GRANTS')) 'Revalidation did not require TLS and inspect grants.'
    if ($script:rejectOnce) {
        $script:rejectOnce = $false
        throw 'MySQL authentication failed (error 1045).'
    }
    $cipher = if ($script:disableTls) { '' } else { 'TLS_AES_256_GCM_SHA384' }
    $schema = if ($script:denyGrant) { 'mysql' } else { 'medislot_phase6_patient' }
    return "$serverUuid`t3307`tmedislot_phase6_patient`tmedislot_p6_patient@127.0.0.1`nSsl_cipher`t$cipher`nGRANT SELECT ON $schema.* TO 'medislot_p6_patient'@'127.0.0.1'"
}

try {
    $result = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account
    $result.Dispose()
    Assert-CacheTest ($script:promptCount -eq 1 -and !(Test-Path -LiteralPath $script:testFile)) 'Default mode persisted a credential.'

    $result = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account -UseCache
    $result.Dispose()
    $blob = [IO.File]::ReadAllText($script:testFile)
    Assert-CacheTest ($blob -cmatch '^01000000[0-9a-f]+$' -and $blob -cne $script:probe) 'Cache file was not DPAPI-encrypted.'
    $result = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account -UseCache
    try {
        Assert-CacheTest ($script:promptCount -eq 2 -and $script:checkCount -eq 3 -and $result.Length -eq 4) 'Cache hit skipped verification or prompted again.'
    } finally { $result.Dispose() }

    $script:probe = '127.0.0.1'
    $script:rejectOnce = $true
    $result = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account -UseCache
    $result.Dispose()
    $replacement = Read-IsolatedCredentialBlob $script:testFile
    try {
        Assert-CacheTest ($script:promptCount -eq 3 -and $script:checkCount -eq 5 -and
            $replacement.Length -eq $script:probe.Length) 'Stale cache was not replaced after fresh verification.'
    } finally { $replacement.Dispose() }

    $blob = [IO.File]::ReadAllText($script:testFile)
    foreach ($failure in 'grant','tls') {
        $script:denyGrant = $failure -eq 'grant'
        $script:disableTls = $failure -eq 'tls'
        $rejected = $false
        try { $null = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account -UseCache }
        catch { $rejected = $_.Exception.Message -match 'unexpected grants|identity or TLS verification failed' }
        Assert-CacheTest ($rejected -and $script:promptCount -eq 3 -and
            [IO.File]::ReadAllText($script:testFile) -ceq $blob) 'Failed verification reused or changed a credential.'
    }
    $script:denyGrant = $false
    $script:disableTls = $false
    [IO.File]::WriteAllText($script:testFile, '')
    $result = Read-VerifiedIsolatedMySqlPassword 'offline' $serverUuid 3307 $account -UseCache
    $result.Dispose()
    Assert-CacheTest ($script:promptCount -eq 4) 'Unreadable cache did not fall back to the prompt.'

    Clear-IsolatedMySqlCredential $serverUuid 3307 $account
    Assert-CacheTest (!(Test-Path -LiteralPath $script:testFile)) 'Clear left an encrypted credential file.'
    Write-Host 'PASS: DPAPI round trip, opt-in, account and port scoping, TLS and grant gates, stale or unreadable cache fallback, and clearing.'
} finally {
    if (Test-Path -LiteralPath $script:testFile) { Remove-Item -LiteralPath $script:testFile -Force }
}
