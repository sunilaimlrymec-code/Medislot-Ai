Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Verification.Phase5.Fixtures.ps1')

function Assert-Equal($expected, $actual, [string] $label) {
    if ($expected -cne $actual) { throw "FAIL: $label" }
}

Assert-Equal 'Password cannot be blank.' (Get-FixturePasswordError 12 12 $true) 'blank input'
Assert-Equal 'Password must contain at least 12 characters.' (Get-FixturePasswordError 11 24 $false) 'character minimum independent of byte count'
Assert-Equal 'Password cannot exceed 72 UTF-8 bytes.' (Get-FixturePasswordError 24 73 $false) 'UTF-8 byte limit'
Assert-Equal $null (Get-FixturePasswordError 12 12 $false) 'minimum accepted'
Assert-Equal $null (Get-FixturePasswordError 24 72 $false) 'byte limit accepted'
Write-Output 'PASS: password validation boundaries.'

# Use the existing public offline test literal. The mock never reads a real password.
$offlineInput = 'offline test only'
$prompts = [Collections.Generic.List[string]]::new()
$messages = [Collections.Generic.List[string]]::new()
$stage = ''
$cancelAt = 0
$rejectFirst = $true
$validation = ${function:Get-FixturePasswordError}

function Read-Host([string] $prompt, [switch] $AsSecureString) {
    if (!$AsSecureString) { throw 'Prompt was not masked.' }
    $prompts.Add($stage)
    if ($prompts.Count -eq $cancelAt) { return [Security.SecureString]::new() }
    return (ConvertTo-SecureString $offlineInput -AsPlainText -Force)
}

function Write-Host([string] $message) { $messages.Add($message) }

function Get-FixturePasswordError([int] $length, [int] $utf8Bytes, [bool] $isBlank) {
    if ($rejectFirst -and $prompts.Count -eq 1) { return (& $validation 11 11 $false) }
    return (& $validation $length $utf8Bytes $isBlank)
}

$entered = Read-FixturePasswords
Assert-Equal 3 $entered.Count 'all passwords collected'
Assert-Equal 'New patient password entry|New patient password entry|New Doctor A password entry|New Doctor B password entry' ($prompts -join '|') 'retry and separate stages'
Assert-Equal 1 $messages.Count 'one retry message'
if (!$messages[0].Contains('at least 12 characters') -or $messages[0].Contains($offlineInput)) {
    throw 'FAIL: retry feedback was unclear or exposed test input.'
}
$entered.Clear()
Write-Output 'PASS: invalid input retries the same masked prompt with clear feedback.'

$rejectFirst = $false
foreach ($cancelAt in 1..3) {
    $prompts.Clear()
    Assert-Equal $null (Read-FixturePasswords) "cancellation on prompt $cancelAt returns no partial passwords"
    Assert-Equal $cancelAt $prompts.Count "cancellation on prompt $cancelAt stops further prompts"
}
Write-Output 'PASS: cancellation is safe at each masked prompt.'
