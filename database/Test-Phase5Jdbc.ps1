Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Verification.Phase5.Live.ps1')

function Assert-Equal($expected, $actual, [string] $label) {
    if ($expected -cne $actual) { throw "FAIL: $label" }
}

# Run the standalone helpers without a JDBC driver, database password or connection.
$java = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$helper = Join-Path $PSScriptRoot 'VerifyPhase5.java'
$doctor = '1835e06e-128b-4b63-b542-792666fc8115'
$day = '2026-12-25'
function Invoke-OfflineJava([string] $source, [string[]] $arguments) {
    $info = New-Object Diagnostics.ProcessStartInfo
    $info.FileName = $java
    $info.Arguments = '"' + $source + '" ' + ($arguments -join ' ')
    $info.UseShellExecute = $false
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.EnvironmentVariables.Remove('CLASSPATH')
    $info.EnvironmentVariables.Remove('PHASE5_DATABASE_PASSWORD')
    $info.EnvironmentVariables.Remove('MEDISLOT_VERIFY_PASSWORD')
    $process = [Diagnostics.Process]::Start($info)
    try {
        $output = $process.StandardOutput.ReadToEndAsync()
        $errors = $process.StandardError.ReadToEndAsync()
        $process.WaitForExit()
        return @{ Code = $process.ExitCode; Output = $output.Result.Trim(); Error = $errors.Result.Trim() }
    } finally { $process.Dispose() }
}

$valid = Invoke-OfflineJava $helper @('schedules', 'doctor', $doctor, $day)
# Exit 1 is the missing driver, proving the UUID and LocalDate passed validation.
Assert-Equal 1 $valid.Code 'approved date passes argument validation before driver loading'
foreach ($case in @(
    @{ Args = @('schedules', 'doctor', '1-1-1-1-1', $day); Name = 'noncanonical UUID' }
    @{ Args = @('schedules', 'doctor', $doctor, '2026-02-30'); Name = 'invalid date' }
    @{ Args = @('schedules', 'doctor', $doctor, '2026-12-25T09:00:00'); Name = 'timestamp used as date' }
    @{ Args = @('schedules', 'doctor', $doctor); Name = 'missing date' }
    @{ Args = @('schedules', 'appointment', $doctor, $day); Name = 'wrong owner' }
    @{ Args = @('slots', 'appointment', $doctor, $day); Name = 'date used as slot schedule UUID' }
    @{ Args = @('slot-count', 'appointment', $doctor, '2026-12-25T05:30:00Z', '2026-12-25T03:30:00Z'); Name = 'reversed slot range' }
)) {
    $actual = Invoke-OfflineJava $helper $case.Args
    Assert-Equal 2 $actual.Code $case.Name
    Assert-Equal 'Invalid JDBC helper arguments.' $actual.Error 'fixed validation message'
}
$window = Invoke-OfflineJava $helper @('window', $day, '09:00', '11:00', 'Asia/Kolkata')
Assert-Equal 0 $window.Code 'offline window check'
Assert-Equal '2026-12-25T03:30:00Z 2026-12-25T05:30:00Z' $window.Output 'approved UTC window'
$wrongBooking = Invoke-OfflineJava (Join-Path $PSScriptRoot 'VerifyMySql.java') @('booking', 'doctor')
Assert-Equal 2 $wrongBooking.Code 'shared helper rejects incorrect booking owner before JDBC'

function Start-Jdbc {
    $process = [pscustomobject]@{
        ExitCode = $fakeCode
        StandardOutput = [pscustomobject]@{ Text = 'unexpected raw helper output' }
    }
    $process.StandardOutput | Add-Member ScriptMethod ReadToEndAsync {
        [Threading.Tasks.Task]::FromResult([string]$this.Text)
    }
    $process | Add-Member ScriptMethod WaitForExit { -not $fakeTimeout }
    return $process
}

$fakeTimeout = $false
foreach ($case in @(
    @{ Code = 2; Message = 'Invalid JDBC helper arguments. Check the required mode, database owner and input types.' }
    @{ Code = 3; Message = 'MySQL login, connection or query failed.' }
    @{ Code = 4; Message = 'Unexpected JDBC query results.' }
    @{ Code = 1; Message = 'JDBC helper could not complete the check.' }
    @{ Code = 0; Message = 'JDBC helper timed out.' }
)) {
    $fakeCode = $case.Code
    $fakeTimeout = $fakeCode -eq 0
    $failure = $null
    try { $null = Invoke-Jdbc 'VerifyPhase5.java' 'schedules' 'doctor' '' }
    catch { $failure = $_.Exception }
    if (!$failure) { throw 'FAIL: helper failure was swallowed.' }
    Assert-Equal $case.Message (Get-Phase5JdbcDiagnostic $failure) 'sanitized PowerShell diagnostic'
}
$fakeTimeout = $false
$fakeCode = 0
$failure = $null
try { $null = Get-JdbcLines 'doctor' 'schedules' }
catch { $failure = $_.Exception }
if (!$failure) { throw 'FAIL: unexpected helper stdout was accepted.' }
Assert-Equal 'Unexpected JDBC query results.' (Get-Phase5JdbcDiagnostic $failure) 'unexpected output withheld'

# Execute only the actual resume branch and its following publication call with mocks.
# The surrounding verifier would start services and ask for credentials.
$tokens = $null
$errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile(
    (Join-Path $PSScriptRoot 'Verify-Phase5.ps1'), [ref]$tokens, [ref]$errors)
if ($errors) { throw 'FAIL: verifier script did not parse.' }
$invoke = $ast.Find({ param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Invoke-Phase5' }, $true)
$branch = $invoke.Body.EndBlock.Statements | Where-Object {
    $_ -is [System.Management.Automation.Language.IfStatementAst] -and $_.Extent.Text.Contains('RUN REMAINING PHASE5 CHECKS')
}
$publication = $invoke.Body.EndBlock.Statements | Where-Object { $_.Extent.Text -ceq 'Test-Publication $fixture $approved' }
if (!$branch -or !$publication) { throw 'FAIL: continuation gate or publication call missing.' }
function Start-AuthorizedServices { }
function Test-ExistingFixtures { Get-DoctorState $doctor $day }
function Read-Host { throw 'FAIL: reached the write approval prompt.' }
function Test-Publication { throw 'FAIL: reached the publication test.' }
$Resume = $true
$approved = @{}
$fakeCode = 3
$failure = $null
try { & ([scriptblock]::Create($branch.Extent.Text + "`n" + $publication.Extent.Text)) }
catch { $failure = $_.Exception }
if (!$failure) { throw 'FAIL: continuation advanced after a failed read.' }
Assert-Equal 'MySQL login, connection or query failed.' (Get-Phase5JdbcDiagnostic $failure) 'failure stopped before write approval'
Write-Output 'PASS: offline JDBC argument validation, UTC conversion, sanitized diagnostics and write-gate protection.'
