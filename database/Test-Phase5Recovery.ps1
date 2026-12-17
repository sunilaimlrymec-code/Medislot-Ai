Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Verification.Phase5.Live.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.Resume.ps1')
Add-Type -Path (Join-Path $PSScriptRoot 'Phase5PublicationDiagnostics.cs')

function Assert-Equal($expected, $actual, [string] $label) {
    if ($expected -cne $actual) { throw "FAIL: $label" }
}

$doctorId = '1835e06e-128b-4b63-b542-792666fc8115'
$scheduleId = 'fec26c9d-6e73-4763-a8f6-630c77793089'
$commandId = 'd20966bd-e7c9-461d-a46a-73372b7ab89a'
$original = "SCHEDULE $scheduleId 2026-12-25T03:30:00Z 2026-12-25T05:30:00Z 1"
$shortened = "SCHEDULE $scheduleId 2026-12-25T03:30:00Z 2026-12-25T05:00:00Z 1"
$pending = "PENDING $commandId $scheduleId 2026-12-25 09:00:00 10:30:00 Asia/Kolkata 2026-12-25T03:30:00Z 2026-12-25T05:00:00Z 30 1"
$revisionOne = @{ revision = 1; commandId = '7d95b299-4f92-4268-bb1a-800642fb8bf3'; accepted = $true }
$revisionTwo = @{ revision = 2; commandId = $commandId; accepted = $true }
$rejected = @{ revision = 2; commandId = $commandId; accepted = $false }
$staged = @($original, 'REVISION 1', $pending)
$completed = @($shortened, 'REVISION 2')
Assert-Equal 'staged' (Get-ShorteningCheckpoint $staged $revisionOne $original $shortened $pending) 'staged checkpoint'
Assert-Equal 'awaiting-doctor' (Get-ShorteningCheckpoint $staged $revisionTwo $original $shortened $pending) 'accepted but not finalized'
Assert-Equal 'complete' (Get-ShorteningCheckpoint $completed $revisionTwo $original $shortened $pending) 'completed checkpoint'
Assert-Equal 'mismatch' (Get-ShorteningCheckpoint $completed $revisionOne $original $shortened $pending) 'old receipt mismatch'
Assert-Equal 'mismatch' (Get-ShorteningCheckpoint $staged $rejected $original $shortened $pending) 'rejected receipt mismatch'
Assert-Equal 'mismatch' (Get-ShorteningCheckpoint @($original, 'REVISION 1', $pending.Replace('10:30:00', '11:00:00')) $revisionOne $original $shortened $pending) 'pending clock mismatch'

$script:mockOutput = $staged -join [Environment]::NewLine
function Invoke-Jdbc { $script:mockOutput }
Assert-Equal 3 @(Get-JdbcLines 'doctor' "schedules doctor $doctorId 2026-12-25").Count 'valid schedule result'
foreach ($bad in @($original, ($staged + 'REVISION 1' -join [Environment]::NewLine),
        (($staged -join [Environment]::NewLine) + [Environment]::NewLine + "RECEIPT 2 $commandId 1"))) {
    $script:mockOutput = $bad
    $failure = $null
    try { $null = Get-JdbcLines 'doctor' "schedules doctor $doctorId 2026-12-25" }
    catch { $failure = $_.Exception }
    if (!$failure) { throw 'FAIL: malformed or cross-mode result accepted.' }
    Assert-Equal 'Unexpected JDBC query results.' (Get-Phase5JdbcDiagnostic $failure) 'sanitized invalid result'
}

$safe = "PHASE5_PUBLICATION doctor http_error $commandId 2 500"
Assert-Equal $safe ([Phase5PublicationDiagnostics]::Sanitize("log prefix : $safe")) 'whitelisted event'
Assert-Equal $null ([Phase5PublicationDiagnostics]::Sanitize("$safe forbidden exception message")) 'raw details withheld'
Assert-Equal $null ([Phase5PublicationDiagnostics]::Sanitize($safe.Replace('http_error', 'unknown_event'))) 'unknown event withheld'

# Use the real recovery orchestration with mocked reads, prompt and HTTP entry point.
$script:reads = [Collections.Generic.Queue[string]]::new()
$script:promptAnswer = ''
$script:posts = 0
$script:prompts = 0
function Read-ShorteningCheckpoint {
    $mode = $script:reads.Dequeue()
    if ($mode -ceq 'mismatch') { throw 'Checkpoint mismatch.' }
    return @{ Mode = $mode }
}
function Read-Host {
    $script:prompts++
    return $script:promptAnswer
}
function Test-Api($label, $status, $port, $method, $path, $token, [switch] $Json) {
    Assert-Equal 200 $status 'retry expects published result'
    Assert-Equal 'POST' $method 'no shortening PUT'
    Assert-Equal "/api/v1/doctors/$doctorId/schedule/publication?expectedCommandId=$commandId" $path 'guarded persisted-command retry'
    $script:posts++
    return @{ publicationStatus = 'PUBLISHED'; scheduleId = $scheduleId }
}
function Write-Result { }
$fixture = @{ SchedulePath = "/api/v1/doctors/$doctorId/schedule"; ScheduleId = $scheduleId; Token = $null }
$script:reads.Enqueue('complete')
Assert-Equal 'complete' (Confirm-ShorteningRecovery $fixture @{}).Mode 'accepted checkpoint skips retry'
Assert-Equal 0 $script:prompts 'accepted checkpoint skips prompt'
$script:reads.Enqueue('staged')
Assert-Equal $null (Confirm-ShorteningRecovery $fixture @{}) 'declined retry stops'
Assert-Equal 0 $script:posts 'declined retry makes no request'
$script:promptAnswer = 'RETRY SAVED PHASE5 SHORTENING'
$script:reads.Enqueue('staged')
$script:reads.Enqueue('mismatch')
try { $null = Confirm-ShorteningRecovery $fixture @{}; throw 'FAIL: mismatch was ignored.' }
catch { Assert-Equal 'Checkpoint mismatch.' $_.Exception.Message 'mismatch before POST' }
Assert-Equal 0 $script:posts 'mismatched checkpoint makes no request'
$script:reads.Enqueue('awaiting-doctor')
$script:reads.Enqueue('awaiting-doctor')
$script:reads.Enqueue('complete')
Assert-Equal 'complete' (Confirm-ShorteningRecovery $fixture @{}).Mode 'approved retry reconciles and rechecks checkpoint'
Assert-Equal 1 $script:posts 'only one guarded POST'
Write-Output 'PASS: checkpoint states, retry approval, strict JDBC output and sanitized publication events.'
