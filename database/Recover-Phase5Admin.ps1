[CmdletBinding()]
param([switch] $CheckOnly, [switch] $Customize, [switch] $InspectOnly)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.Live.ps1')

$email = 'phase4-admin-b7690a82993646f1a78302e488b193ba@example.test'
$targetEmail = if ($Customize) { 'admin@gmail.com' } else { $email }
$ports = @{ gateway = 8080; patient = 8081 }
$jars = @{}
$passwords = @{}
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$report = $null
$http = $null
$libraryFolder = $null
$first = $null
$second = $null
$password = $null
$jwtKey = $null
$stage = 'offline preflight'
$committed = $false
$exitCode = 1

function Read-LocalPassword([Security.SecureString] $secret) {
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
}

function Invoke-Recovery([string] $mode, [string] $id) {
    $settings = @{}
    $secretVariable = ''
    if ($mode -ne 'check') { $secretVariable = 'PHASE5_RECOVERY_DB_PASSWORD' }
    if ($mode -in 'reset', 'customize') { $settings.PHASE5_RECOVERY_NEW_PASSWORD = $password }
    $source = Join-Path $PSScriptRoot 'RecoverPhase5Admin.java'
    $process = Start-OwnedJava "-cp `"$libraryFolder\*`" `"$source`" $mode $id" $settings 'patient' $secretVariable -CaptureStdout
    $output = $process.StandardOutput.ReadToEndAsync()
    if (!$process.WaitForExit(45000)) { throw 'Recovery helper timed out.' }
    if ($process.ExitCode -eq 2) {
        Write-Host "Requested address is already in use: $targetEmail."
        throw 'Requested address is already in use.'
    }
    if ($process.ExitCode -ne 0) { throw 'Recovery helper failed.' }
    return $output.GetAwaiter().GetResult().Trim()
}

function Invoke-LocalAdminRecovery {
    Assert-Phase5PortsFree @(8080, 8081)
    $script:java = Get-Phase5Java
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    Add-Type -AssemblyName System.Net.Http
    $script:libraryFolder = Join-Path ([IO.Path]::GetTempPath()) ("medislot-recovery-" + [guid]::NewGuid())
    $null = [IO.Directory]::CreateDirectory($libraryFolder)
    foreach ($owner in 'patient', 'gateway') {
        $module = if ($owner -eq 'patient') { 'patient-service' } else { 'api-gateway' }
        $archive = Open-Phase5Jar $module
        try {
            $jars[$owner] = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
            if ($owner -eq 'patient') {
                foreach ($entry in $archive.Entries | Where-Object FullName -Like 'BOOT-INF/lib/*.jar') {
                    $target = Join-Path $libraryFolder ([IO.Path]::GetFileName($entry.FullName))
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target)
                }
            }
        } finally { $archive.Dispose() }
    }
    $null = Invoke-Recovery 'check'
    Write-Host 'PASS: Java 25, packaged services, free ports, JDBC driver and BCrypt cost 12.'
    if ($CheckOnly) { return }

    $script:stage = 'read-only account check'
    $passwords.patient = Read-MySqlPassword 'medislot_patient'
    $inspectMode = if ($Customize) { 'inspect-customization' } else { 'inspect' }
    $id = Invoke-Recovery $inspectMode
    if ($id -cnotmatch '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$') {
        throw 'The approved account could not be verified.'
    }
    Write-Host "Active ADMIN confirmed: $email ($id)"
    if ($Customize) { Write-Host "PASS: $targetEmail is unused." }
    if ($InspectOnly) { return }
    $script:stage = 'local password prompts'
    $script:first = Read-Host 'Choose a new application ADMIN password' -AsSecureString
    $script:second = Read-Host 'Confirm the new application ADMIN password' -AsSecureString
    $script:password = Read-LocalPassword $first
    if ($password -cne (Read-LocalPassword $second) -or $password.Length -lt 12 -or
            [Text.Encoding]::UTF8.GetByteCount($password) -gt 72 -or !$password.Trim()) {
        throw 'Passwords must match, contain at least 12 characters, and fit within 72 UTF-8 bytes.'
    }
    $confirmation = if ($Customize) { 'UPDATE EXISTING ADMIN EMAIL AND PASSWORD' } else { 'RESET EXISTING ADMIN' }
    if ((Read-Host "Type $confirmation to approve the displayed account change") -cne $confirmation) {
        Write-Host 'Stopped before any database write.'
        return
    }

    $script:jwtKey = New-RandomSecret
    $script:identitySecret = ''
    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.AllowAutoRedirect = $false
    $handler.UseProxy = $false
    $script:http = [Net.Http.HttpClient]::new($handler)
    $http.Timeout = [TimeSpan]::FromSeconds(10)
    $null = Start-ServiceJar 'patient'
    $null = Start-ServiceJar 'gateway'

    $script:stage = 'account recovery transaction'
    $writeMode = if ($Customize) { 'customize' } else { 'reset' }
    if ((Invoke-Recovery $writeMode $id) -cne 'COMMITTED') { throw 'No commit acknowledgement.' }
    $script:committed = $true
    Write-Host "PASS: account update committed for $targetEmail."
    $reply = Test-Api 'normal Gateway login with the new password' 200 8080 'POST' '/api/v1/auth/login' @{
        email = $targetEmail; password = $password
    } -Json
    $claims = Read-JwtClaims $reply.accessToken
    Assert-Passed ($claims.role -ceq 'ADMIN' -and $claims.sub -ceq $id) 'Gateway login returned ADMIN for the original account ID'
}

try {
    Invoke-LocalAdminRecovery
    $exitCode = 0
} catch {
    if ($stage -eq 'offline preflight') {
        Write-Host "FAIL: $stage. $($_.Exception.GetBaseException().Message)"
    } else {
        Write-Host "FAIL: $stage. Raw responses are withheld."
        if ($committed) { Write-Host 'The database update committed. Do not rerun the reset to troubleshoot login.' }
        elseif ($stage -eq 'account recovery transaction') { Write-Host 'No commit acknowledgement. Verify account access before retrying.' }
    }
} finally {
    $password = $null
    if ($first) { $first.Dispose() }
    if ($second) { $second.Dispose() }
    foreach ($secret in $passwords.Values) { $secret.Dispose() }
    foreach ($process in $processes) {
        try { Stop-OwnedProcess $process } catch { $exitCode = 1 } finally { $process.Dispose() }
    }
    $jwtKey = $null
    if ($http) { $http.Dispose() }
    if ($libraryFolder) {
        try {
            foreach ($file in Get-ChildItem -LiteralPath $libraryFolder -Filter '*.jar' -File) {
                Remove-Item -LiteralPath $file.FullName
            }
            Remove-Item -LiteralPath $libraryFolder
        } catch { $exitCode = 1 }
    }
    try { Assert-Phase5PortsFree @(8080,8081) } catch { $exitCode = 1 }
}
exit $exitCode
