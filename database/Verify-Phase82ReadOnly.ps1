[CmdletBinding()]
param(
    [string] $MySqlPath = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
$log = Join-Path $root '.local-kafka/phase-8.2.log'
$uuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
$memory = '--protocol=MEMORY --shared-memory-base-name=MediSlotPhase6Setup --user=root'
$secret = Read-Host 'Existing isolated MySQL root password' -AsSecureString

function Read-Sql([string] $query) {
    Invoke-MySqlQuery $MySqlPath $memory $secret "START TRANSACTION READ ONLY; $query COMMIT;"
}

function Write-Evidence([string] $message) {
    $message | Tee-Object -FilePath $log -Append
}

try {
    if (!$secret.Length) { throw 'An existing masked password is required.' }
    Assert-IsolatedRoot $MySqlPath $memory $secret $uuid $mainUuid $data
    Write-Evidence "Authenticated isolated MySQL identity: $uuid on 3307."
    $histories = [ordered]@{
        medislot_phase6_patient = '1:1'
        medislot_phase6_doctor = '1:1,2:1'
        medislot_phase6_appointment = '1:1,2:1,3:1,4:1'
        medislot_phase7_billing = '1:1,2:1'
    }
    foreach ($schema in $histories.Keys) {
        $actual = Read-Sql "SELECT GROUP_CONCAT(CONCAT(COALESCE(version,'none'),':',success) ORDER BY installed_rank) FROM $schema.flyway_schema_history;"
        if ($actual -cne $histories[$schema]) { throw "Unexpected Flyway history for $schema." }
        Write-Evidence "${schema} Flyway history: $actual"
    }

    $fixture = Read-Sql @'
SELECT a.appointment_id, a.patient_id, a.doctor_id, a.consultation_fee, a.appointment_status
FROM medislot_phase6_appointment.appointments a
WHERE a.appointment_id = 'c6231641-a0be-4256-9efa-25823e98d768';
'@
    $appointment, $patient, $doctor, $fee, $status = $fixture -split "`t"
    $idPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
    if ($appointment -notmatch $idPattern -or $patient -notmatch $idPattern -or
        $doctor -notmatch $idPattern -or $fee -ne '800.00' -or $status -ne 'COMPLETED') {
        throw 'The prior approved Phase 7.1 appointment does not match the expected fixture.'
    }
    $patientMatches = Read-Sql @"
SELECT COUNT(*) FROM medislot_phase6_patient.patients p
JOIN medislot_phase6_patient.users u ON u.user_id=p.user_id
WHERE p.patient_id='$patient' AND BINARY p.full_name='Sanjay' AND u.role='PATIENT' AND u.active=1;
"@
    $doctorUser = Read-Sql @"
SELECT user_id FROM medislot_phase6_doctor.doctors
WHERE doctor_id='$doctor' AND BINARY full_name='Dr. Shreyas Kulkarni'
AND consultation_fee=800.00 AND active=1;
"@
    if ($patientMatches -ne '1' -or $doctorUser -notmatch $idPattern -or
        (Read-Sql "SELECT COUNT(*) FROM medislot_phase6_patient.users WHERE user_id='$doctorUser' AND role='DOCTOR' AND active=1;") -ne '1') {
        throw 'Approved patient or doctor is no longer eligible.'
    }
    Write-Evidence "Approved Phase 7.1 reference: appointment=$appointment patient=$patient doctor=$doctor fee=800.00 INR."
    $slots = Read-Sql @"
SELECT slot_id, start_at, end_at
FROM medislot_phase6_appointment.appointment_slots
WHERE doctor_id='$doctor' AND slot_status='AVAILABLE'
AND start_at > UTC_TIMESTAMP(6) + INTERVAL 2 MINUTE
ORDER BY start_at LIMIT 5;
"@
    if ($slots) {
        Write-Evidence "Available candidate slots (slot ID, UTC start, UTC end):`n$slots"
    } else {
        Write-Evidence 'No future available slot for the approved doctor. An exact schedule window must be approved before publication.'
    }
} catch {
    Write-Evidence "Read-only preflight failed. $($_.Exception.Message)"
    throw
} finally {
    $secret.Dispose()
}
