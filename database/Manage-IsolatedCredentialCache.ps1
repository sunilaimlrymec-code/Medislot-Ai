[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateSet('VerifyAndCache','RecoverPatientAndCache','RecoverBillingAndCache','Clear')] [string] $Action,
    [Parameter(Mandatory)] [ValidateSet('Patient','Doctor','Appointment','Billing','All')] [string] $Account
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

$accounts = [ordered]@{
    Patient = @{ User='medislot_p6_patient'; Schema='medislot_phase6_patient' }
    Doctor = @{ User='medislot_p6_doctor'; Schema='medislot_phase6_doctor' }
    Appointment = @{ User='medislot_p6_appointment'; Schema='medislot_phase6_appointment' }
    Billing = @{ User='medislot_p7_billing'; Schema='medislot_phase7_billing' }
}
$targets = if ($Account -eq 'All') { $accounts.Values } else { $accounts[$Account] }
$serverUuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'

if ($Action -eq 'Clear') {
    foreach ($target in $targets) { Clear-IsolatedMySqlCredential $serverUuid 3307 $target }
    Write-Host "Cleared isolated MySQL credential cache for $Account."
    return
}

$client = Resolve-Executable 'mysql.exe' 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
if ($Action -in 'RecoverPatientAndCache','RecoverBillingAndCache') {
    $recoveryAccount = if ($Action -eq 'RecoverBillingAndCache') { 'Billing' } else { 'Patient' }
    if ($Account -ne $recoveryAccount) { throw "This recovery action is only for the isolated $recoveryAccount runtime account." }
    $secrets = [Collections.Generic.List[Security.SecureString]]::new()
    function Read-Secret([string] $label) {
        $value = Read-Host $label -AsSecureString
        $secrets.Add($value)
        if (!$value.Length) { throw 'No password was entered.' }
        return $value
    }

    try {
        $target = $accounts[$recoveryAccount]
        $rootSecret = Read-Secret 'Existing isolated MySQL root password on port 3307'
        $mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
        $secret = Reset-IsolatedRuntimePassword $client $serverUuid $mainUuid $target $rootSecret
        if (!$secret) { throw "$recoveryAccount recovery was declined. The cache was not changed." }
        Confirm-IsolatedMySqlCredential $client $serverUuid 3307 $target $secret
        $path = Get-IsolatedCredentialPath $serverUuid 3307 $target
        Write-IsolatedCredentialBlob $path $secret -RequireWrite
        $cached = Read-IsolatedCredentialBlob $path
        if (!$cached) { throw "The $recoveryAccount credential was recovered, but the cache readback failed." }
        try { Confirm-IsolatedMySqlCredential $client $serverUuid 3307 $target $cached }
        finally { $cached.Dispose() }
        Write-Host "PASS: Recovered and cached the isolated $recoveryAccount credential. Cache-only TLS login and scoped grants verified."
    } finally {
        foreach ($value in $secrets) { $value.Dispose() }
    }
    return
}

foreach ($target in $targets) {
    $secret = Read-VerifiedIsolatedMySqlPassword $client $serverUuid 3307 $target -UseCache
    if (!$secret) { throw "Existing authentication failed for $($target.User). No password was reset." }
    try { Write-Host "Verified TLS, isolated server identity and scoped grants for $($target.User)." }
    finally { $secret.Dispose() }
}
