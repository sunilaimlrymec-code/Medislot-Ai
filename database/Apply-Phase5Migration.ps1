[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('doctor', 'appointment')][string] $Owner,
    [switch] $CheckOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.ps1')
$process = $null
$secret = $null
$libraryFolder = $null
$stage = 'credential-free migration preflight'
$code = 1
try {
    $java = Get-Phase5Java
    $javac = Resolve-Executable 'javac.exe' (Join-Path (Split-Path -Parent $java) 'javac.exe')
    Assert-Phase5PortsFree
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $module = "$Owner-service"
    $archive = Open-Phase5Jar $module
    try {
        Assert-Phase5PackagedMigrations $archive $module
        $libraryFolder = Join-Path ([IO.Path]::GetTempPath()) ("medislot-phase5-migration-" + [guid]::NewGuid())
        $null = [IO.Directory]::CreateDirectory($libraryFolder)
        foreach ($entry in $archive.Entries | Where-Object FullName -Like 'BOOT-INF/lib/*.jar') {
            $target = Join-Path $libraryFolder ([IO.Path]::GetFileName($entry.FullName))
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $target)
        }
    } finally {
        $archive.Dispose()
    }
    $migrator = Join-Path $PSScriptRoot 'MigratePhase5.java'
    $validator = Join-Path $PSScriptRoot 'VerifyPhase5.java'
    $compile = New-ExecutableStartInfo $javac "-cp `"$libraryFolder\*`" -d `"$libraryFolder`" `"$migrator`" `"$validator`""
    $process = [Diagnostics.Process]::Start($compile)
    $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
    $diagnostics = $process.StandardError.ReadToEndAsync()
    if (!$process.WaitForExit(45000)) { throw 'Migration verifier compilation timed out.' }
    if ($process.ExitCode -ne 0) { throw "Migration verifier compilation failed. $($diagnostics.GetAwaiter().GetResult().Trim())" }
    $process.Dispose()
    $process = $null
    $arguments = "-cp `"$libraryFolder;$libraryFolder\*`" MigratePhase5"
    $info = New-Phase5JavaInfo "$arguments check"
    $process = [Diagnostics.Process]::Start($info)
    $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
    $diagnostics = $process.StandardError.ReadToEndAsync()
    if (!$process.WaitForExit(45000)) { throw 'Packaged Flyway launcher timed out.' }
    if ($process.ExitCode -ne 0) { throw "Packaged Flyway launcher failed. $($diagnostics.GetAwaiter().GetResult().Trim())" }
    $process.Dispose()
    $process = $null
    Write-Host "PASS: $module migration launcher, packaged SQL and free ports."
    if ($CheckOnly) {
        $code = 0
    } else {
        $stage = 'migration approval'
        Write-Host "Use only an authorized migration account for ${Owner}_db. Stop other writers and verify the backup first."
        $phrase = "APPLY $($Owner.ToUpperInvariant()) V2"
        if ((Read-Host "Type $phrase only after separate approval and a verified backup") -cne $phrase) {
            Write-Host 'STOPPED: migration approval was not given.'
            $code = 0
        } else {
            $stage = 'migration execution'
            $username = Read-Host 'Authorized MySQL migration username'
            if ($username -notmatch '^[A-Za-z0-9_-]{1,32}$' -or $username -match '^medislot_(patient|doctor|appointment|billing)$') {
                throw 'Use a separate migration account.'
            }
            $secret = Read-MySqlPassword $username
            Assert-Phase5PortsFree
            $directory = Join-Path $root "$module/src/main/resources/db/migration"
            $info = New-Phase5JavaInfo "$arguments $Owner `"$directory`""
            $info.EnvironmentVariables['PHASE5_MIGRATION_USER'] = $username
            Set-ChildPassword $info 'PHASE5_MIGRATION_PASSWORD' $secret
            try {
                $process = [Diagnostics.Process]::Start($info)
            } finally {
                $info.EnvironmentVariables.Remove('PHASE5_MIGRATION_PASSWORD')
                $info.EnvironmentVariables.Remove('PHASE5_MIGRATION_USER')
            }
            $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
            $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
            if (!$process.WaitForExit(600000) -or $process.ExitCode -ne 0) { throw 'Migration did not pass.' }
            Write-Host "PASS: $module V2 applied and Flyway history and schema checks passed."
            $code = 0
        }
    }
} catch {
    if ($stage -eq 'credential-free migration preflight') {
        Write-Host "FAIL: $stage. $($_.Exception.GetBaseException().Message)"
    } else {
        Write-Host "FAIL: $stage. Raw process output is withheld."
    }
    if ($stage -eq 'migration execution') {
        Write-Host 'Stop and review Flyway history and schema against the verified backup before retrying.'
    }
} finally {
    if ($process) {
        try { Stop-OwnedProcess $process } catch { $code = 1 } finally { $process.Dispose() }
    }
    if ($secret) { $secret.Dispose() }
    if ($libraryFolder) {
        try {
            # Remove only the extracted JAR files and then the empty directory we created.
            foreach ($file in Get-ChildItem -LiteralPath $libraryFolder -File |
                    Where-Object { $_.Extension -in '.jar', '.class' }) {
                Remove-Item -LiteralPath $file.FullName
            }
            Remove-Item -LiteralPath $libraryFolder
        } catch {
            Write-Host 'FAIL: temporary migration library cleanup.'
            $code = 1
        }
    }
}
exit $code
