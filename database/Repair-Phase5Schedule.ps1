[CmdletBinding(DefaultParameterSetName = 'Inspect')]
param(
    [Parameter(Mandatory, ParameterSetName = 'Offline')][switch] $CheckOnly,
    [Parameter(Mandatory, ParameterSetName = 'Apply')][switch] $Apply,
    [Parameter(Mandatory, ParameterSetName = 'Apply')][string] $BackupPath
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.ps1')
$java = Get-Phase5Java
$source = Join-Path $PSScriptRoot 'RepairPhase5Schedule.java'
if ($CheckOnly) {
    & $java $source check
    exit $LASTEXITCODE
}

Assert-Phase5PortsFree @(8080..8086)
if ($Apply) {
    $backup = Get-Item -LiteralPath $BackupPath
    if ($backup -isnot [IO.FileInfo] -or $backup.Extension -ine '.sql' -or $backup.Length -eq 0) {
        throw 'Provide the fresh Workbench SQL export.'
    }
    $hash = (Get-FileHash -LiteralPath $backup.FullName).Hash
    if ($hash -ceq '5DB7B8441D809945A7FD0EF721F01ABE8E6AB1A6A83DFCD157F663A3C63AA800') {
        throw 'This is the V1 backup. Export Doctor and Appointment again before repair.'
    }
    foreach ($marker in 'pending_schedule_changes', 'doctor_slot_publications',
            'fec26c9d-6e73-4763-a8f6-630c77793089', 'c08bd07e-94dc-4f9f-85b7-ce3439d54bd4',
            'b178624a-eff4-470c-a0ad-f22f138f301b', 'd85c042c-3d6c-4bb0-9f02-5edda4e1c5ee',
            '17aea364-3193-4e96-a157-d9b961dc9a36') {
        if (!(Select-String -LiteralPath $backup.FullName -SimpleMatch $marker -Quiet)) {
            throw 'The backup lacks an expected V2 table or fixture identifier.'
        }
    }
    Write-Host "Backup SHA-256: $hash"
    if ((Read-Host 'After separate approval, verify the backup and type REPAIR EXISTING PHASE5 SCHEDULE') -cne
            'REPAIR EXISTING PHASE5 SCHEDULE') {
        Write-Host 'Stopped before any database connection.'
        return
    }
}

$username = Read-Host 'Existing authorized maintenance MySQL username'
if ($username -notmatch '^[A-Za-z0-9_-]{1,32}$' -or $username -match '^medislot_(patient|doctor|appointment|billing)$') {
    throw 'Use an existing maintenance account authorized for both schemas.'
}
$secret = Read-MySqlPassword $username
$process = $null
$ownsDriver = $false
$driver = Join-Path ([IO.Path]::GetTempPath()) 'medislot-phase5-schedule-repair-driver.jar'
$exitCode = 1
try {
    Assert-Phase5PortsFree @(8080..8086)
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = Open-Phase5Jar 'patient-service'
    try {
        $entries = @($archive.Entries | Where-Object FullName -Like 'BOOT-INF/lib/mysql-connector-j-*.jar')
        if ($entries.Count -ne 1) { throw 'Expected exactly one packaged MySQL driver.' }
        $file = [IO.File]::Open($driver, [IO.FileMode]::CreateNew)
        $ownsDriver = $true
        try {
            $stream = $entries[0].Open()
            try { $stream.CopyTo($file) } finally { $stream.Dispose() }
        } finally { $file.Dispose() }
    } finally { $archive.Dispose() }
    $mode = if ($Apply) { 'apply' } else { 'inspect' }
    $info = New-Phase5JavaInfo "-cp `"$driver`" `"$source`" $mode"
    $info.EnvironmentVariables['PHASE5_REPAIR_USER'] = $username
    Set-ChildPassword $info 'PHASE5_REPAIR_PASSWORD' $secret
    try { $process = [Diagnostics.Process]::Start($info) }
    finally {
        $info.EnvironmentVariables.Remove('PHASE5_REPAIR_USER')
        $info.EnvironmentVariables.Remove('PHASE5_REPAIR_PASSWORD')
    }
    $output = $process.StandardOutput.ReadToEndAsync()
    $errors = $process.StandardError.ReadToEndAsync()
    if (!$process.WaitForExit(120000)) {
        throw 'Timed out. Inspect the rows before retrying, since commit may have been attempted.'
    }
    $message = $output.GetAwaiter().GetResult().Trim()
    if ($process.ExitCode -ne 0) {
        $safeFailure = $errors.GetAwaiter().GetResult().Trim()
        if ($safeFailure -match '^[A-Za-z0-9 ,().-]+$') { Write-Host $safeFailure }
        throw 'Repair did not report success. Inspect the rows before retrying.'
    }
    Write-Host $message
    $exitCode = 0
} finally {
    if ($process) {
        try { Stop-OwnedProcess $process } finally { $process.Dispose() }
    }
    $secret.Dispose()
    if ($ownsDriver) { Remove-Item -LiteralPath $driver }
}
exit $exitCode
