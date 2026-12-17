[CmdletBinding()]
param(
    [ValidateRange(1024, 65535)][int] $MySqlPort = 3307,
    [string] $MySqlPath = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe',
    [string] $ServerUuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b',
    [string] $MainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b',
    [switch] $CheckOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

$patient = @{ Schema = 'medislot_phase6_patient'; User = 'medislot_p6_patient' }
$doctor = @{ Schema = 'medislot_phase6_doctor'; User = 'medislot_p6_doctor' }
$appointment = @{ Schema = 'medislot_phase6_appointment'; User = 'medislot_p6_appointment' }
$migration = @{ Schema = $appointment.Schema; User = 'medislot_p6_migration' }
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$services = [Collections.Generic.List[Diagnostics.Process]]::new()
$uuidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$gateway = 'http://127.0.0.1:8080'
$testKeys = @('sanjay-booking-001', 'vardhan-booking-001', 'target-slot-001', 'reschedule-001')
$stage = 'local prerequisites'
$exitCode = 1
$migrationMayHaveRun = $false
$apiWritesMayHaveRun = $false

function Read-Secret([string] $prompt) {
    $secret = Read-Host $prompt -AsSecureString
    $secrets.Add($secret)
    if (!$secret.Length) { throw 'A required masked value was empty.' }
    return $secret
}

function Read-TestSql($account, [string] $sql) {
    $connection = "--protocol=TCP --host=127.0.0.1 --port=$MySqlPort --ssl-mode=REQUIRED --user=$($account.User) --database=$($account.Schema)"
    try {
        $output = Invoke-MySqlQuery $mysql $connection $account.Secret "START TRANSACTION READ ONLY; $sql COMMIT;"
    } catch {
        $reason = $_.Exception.Message
        if ($reason -match '^MySQL (authentication failed|permission denied|connection or TLS negotiation failed|rejected the operation|connection or query timed out|client )' -or
            $reason -match '^Fixture validation failed\. Required MySQL object missing') {
            Write-Host "MySQL check for $($account.User) on 127.0.0.1:${MySqlPort}/$($account.Schema). $reason"
            if ($reason -eq 'MySQL authentication failed (error 1045).') {
                Write-Host 'MySQL rejected the credential. Error 1045 alone does not identify the cause.'
            }
        }
        throw
    }
    return $output -split '\r?\n' | Where-Object { $_ }
}

function Assert-TestConnection($account) {
    $expected = @($account.Schema, $serverUuid, $MySqlPort, "$($account.User)@127.0.0.1") -join "`t"
    $actual = @(Read-TestSql $account "SELECT DATABASE(), @@server_uuid, @@port, CURRENT_USER();")
    if ($actual.Count -ne 1 -or $actual[0] -cne $expected) { throw 'Unexpected MySQL target.' }
    Assert-TestGrants $account
}

function Assert-TestGrants($account) {
    # MySQL can display literal underscores as escaped pattern characters in SHOW GRANTS.
    $schemaGrant = ' ON `?' + ([regex]::Escape($account.Schema) -replace '_', '(?:\\)?_') + '`?\.\* TO '
    $scoped = $false
    foreach ($grant in @(Read-TestSql $account 'SHOW GRANTS;')) {
        if ($grant -match '^GRANT USAGE ON \*\.\* TO ' -and $grant -notmatch 'WITH GRANT OPTION') { continue }
        if ($grant -notmatch $schemaGrant -or $grant -match 'WITH GRANT OPTION') {
            throw "Unexpected grants for $($account.User)."
        }
        $scoped = $true
    }
    if (!$scoped) { throw "Missing schema grants for $($account.User)." }
}

function Assert-History($account, [string] $expected) {
    $history = Read-TestSql $account @'
SELECT GROUP_CONCAT(CONCAT(COALESCE(version, 'none'), ':', success)
                    ORDER BY installed_rank SEPARATOR ',') FROM flyway_schema_history;
'@
    if ($history -cne $expected) { throw "Unexpected Flyway history in $($account.Schema)." }
}

function Assert-PortsFree {
    if (Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
            Where-Object LocalPort -In @(8080, 8081, 8082, 8083)) {
        throw 'Ports 8080 through 8083 must be free.'
    }
}

function Start-TestService([string] $module, [int] $port, $account, [string] $prefix, [switch] $applyV3) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    $flyway = if ($applyV3) { '--spring.flyway.enabled=true --spring.flyway.target=3 --spring.flyway.baseline-on-migrate=false' }
              else { '--spring.flyway.enabled=false' }
    $info = New-ExecutableStartInfo $java "-jar `"$jar`" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port=$port $flyway"
    $child = $info.EnvironmentVariables
    $child['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    $child['PATIENT_SERVICE_URL'] = 'http://127.0.0.1:8081'
    $child['DOCTOR_SERVICE_URL'] = 'http://127.0.0.1:8082'
    $child['APPOINTMENT_SERVICE_URL'] = 'http://127.0.0.1:8083'
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    Set-ChildPassword $info 'DOCTOR_IDENTITY_TOKEN' $identityToken
    Set-ChildPassword $info 'DOCTOR_PUBLICATION_TOKEN' $publicationToken
    if ($account) {
        $child["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:$MySqlPort/$($account.Schema)?sslMode=REQUIRED"
        $child["${prefix}_DB_USERNAME"] = $account.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $account.Secret
    }
    if ($applyV3) {
        $child['SPRING_FLYWAY_URL'] = $child['APPOINTMENT_DB_URL']
        $child['SPRING_FLYWAY_USER'] = $migration.User
        Set-ChildPassword $info 'SPRING_FLYWAY_PASSWORD' $migration.Secret
    }
    $process = [Diagnostics.Process]::Start($info)
    $services.Add($process)
    $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
    $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    do {
        if ($process.HasExited) { throw "$module exited during startup." }
        try {
            $health = Invoke-RestMethod -Uri "http://127.0.0.1:$port/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Milliseconds 750
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$module health check timed out."
}

function Invoke-PatientAuth([string] $action, [string] $email, [Security.SecureString] $secret, [string] $name) {
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try {
        $request = @{ email = $email; password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
        if ($action -eq 'register') { $request.displayName = $name }
        return Invoke-RestMethod -Method Post -Uri "$gateway/api/v1/auth/$action" -TimeoutSec 10 `
            -ContentType 'application/json' -Body ($request | ConvertTo-Json -Compress)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

function Get-PatientFixture([string] $email, [string] $name) {
    # These parameters come only from the approved constants below.
    $rows = @(Read-TestSql $patient @"
SELECT CONCAT(u.user_id, ':', p.patient_id)
FROM users u JOIN patients p ON p.user_id = u.user_id
WHERE BINARY u.email = '$email' AND BINARY p.full_name = '$name' AND u.role = 'PATIENT' AND u.active = 1;
"@)
    $ids = if ($rows.Count -eq 1) { $rows[0] -split ':' }
    if (@($ids).Count -ne 2 -or $ids[0] -cnotmatch $uuidPattern -or $ids[1] -cnotmatch $uuidPattern) {
        throw 'Expected one active approved patient profile.'
    }
    return @{ UserId = $ids[0]; PatientId = $ids[1] }
}

try {
    if ($MySqlPort -in @(3306, 8080, 8081, 8082, 8083)) { throw 'Use the dedicated test MySQL port.' }
    if (!(Test-Path -LiteralPath $MySqlPath -PathType Leaf)) {
        Write-Host 'The specified MySQL executable was not found. Set -MySqlPath to the mysql.exe used by setup.'
        throw 'MySQL executable unavailable.'
    }
    $mysql = (Get-Item -LiteralPath $MySqlPath).FullName
    if (!$CheckOnly) {
        $preferredJava = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { '' }
        $java = Resolve-Executable 'java.exe' $preferredJava
        $maven = Resolve-Executable 'mvn.cmd' ''
        Assert-PortsFree
        foreach ($module in @('patient-service', 'doctor-service', 'appointment-service', 'api-gateway')) {
            if (!(Test-Path -LiteralPath (Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar") -PathType Leaf)) {
                throw "Missing verified Phase 6 JAR for $module."
            }
        }
    }
    if ($serverUuid -cnotmatch $uuidPattern) { throw 'Supply the approved isolated server UUID.' }
    if ($mainUuid -cnotmatch $uuidPattern -or $mainUuid -ceq $serverUuid) {
        throw 'The isolated instance must have its own server UUID.'
    }
    $stage = 'isolated MySQL connection and fixture preflight'
    foreach ($account in @($patient, $doctor, $appointment, $migration)) {
        $account.Secret = Read-Secret "MySQL password for $($account.User)"
        try {
            Assert-TestConnection $account
        } catch {
            if ($CheckOnly -or $MySqlPort -ne 3307 -or $account.User -cne $patient.User -or
                $_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
            $stage = 'guarded isolated patient password correction'
            $corrected = Reset-Phase6PatientPassword $mysql $serverUuid $mainUuid $patient
            if (!$corrected) {
                Write-Host 'Stopped before changing the isolated patient password.'
                return
            }
            $patient.Secret = $corrected
            $stage = 'isolated MySQL connection and fixture preflight'
            Assert-TestGrants $patient
        }
    }
    Assert-History $patient '1:1'
    Assert-History $doctor '1:1,2:1'
    Assert-History $appointment '1:1,2:1'
    if ((Read-TestSql $appointment "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='appointment_receipts';") -ne '0') {
        throw 'Expected a fresh V2 isolated Appointment schema.'
    }
    $patientA = Get-PatientFixture 'sanjay@example.test' 'Sanjay'
    if ((Read-TestSql $patient "SELECT COUNT(*) FROM users WHERE email='vardhan@gmail.com';") -ne '0') {
        throw 'Patient B already exists in the isolated copy.'
    }
    $doctorIds = @(Read-TestSql $doctor @'
SELECT doctor_id FROM doctors
WHERE BINARY full_name = 'Dr. Shreyas Kulkarni' AND BINARY specialization = 'Cardiology'
  AND consultation_fee = 800.00 AND active = 1;
'@)
    if ($doctorIds.Count -ne 1 -or $doctorIds[0] -cnotmatch $uuidPattern) {
        throw 'Expected exactly one active doctor with the approved profile and current fee.'
    }
    $doctorId = $doctorIds[0]
    # 10:00 to 11:00 Asia/Kolkata is 04:30 to 05:30 UTC.
    $slots = @(Read-TestSql $appointment @"
SELECT s.slot_id FROM appointment_slots s
WHERE s.doctor_id = '$doctorId' AND s.slot_status = 'AVAILABLE' AND s.schedule_retired = 0
  AND s.start_at > UTC_TIMESTAMP(6)
  AND ((s.start_at = '2026-12-27 04:30:00' AND s.end_at = '2026-12-27 05:00:00')
    OR (s.start_at = '2026-12-27 05:00:00' AND s.end_at = '2026-12-27 05:30:00'))
  AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.reserved_slot_id = s.slot_id)
ORDER BY s.start_at;
"@)
    if ($slots.Count -ne 2 -or @($slots | Where-Object { $_ -cnotmatch $uuidPattern }).Count) {
        throw 'Both approved slots must be future, available, and unreserved.'
    }
    $slotFilter = "'$($slots[0])', '$($slots[1])'"
    $cancelled = "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($slotFilter) AND appointment_status='CANCELLED' AND cancelled_at IS NOT NULL AND reserved_slot_id IS NULL;"
    $before = [int](Read-TestSql $appointment $cancelled)
    Write-Host 'PASS: isolated databases, fixture patient and doctor, and both approved slots verified.'
    if ($CheckOnly) { return }

    $stage = 'approval and masked application credentials'
    if ((Read-Host "Type VERIFY PHASE6 ISOLATED to apply V3 and run the approved writes on port $MySqlPort") -cne 'VERIFY PHASE6 ISOLATED') {
        Write-Host 'Stopped before applying V3 or running the appointment tests.'
        return
    }
    $signingKey = Read-Secret 'Approved test JWT signing key (Base64)'
    $identityToken = Read-Secret 'Approved Doctor identity token'
    $publicationToken = Read-Secret 'Approved Doctor publication token'
    $passwordA = Read-Secret 'Existing Sanjay password'
    $passwordB = Read-Secret 'Approved vardhan password'
    if ($passwordB.Length -lt 12 -or $passwordB.Length -gt 72) { throw 'Patient B password length is invalid.' }
    Assert-PortsFree

    $stage = 'service startup and isolated V3'
    Start-TestService 'patient-service' 8081 $patient 'PATIENT'
    Start-TestService 'doctor-service' 8082 $doctor 'DOCTOR'
    Assert-TestConnection $migration
    Assert-History $migration '1:1,2:1'
    $migrationMayHaveRun = $true
    Start-TestService 'appointment-service' 8083 $appointment 'APPOINTMENT' -ApplyV3
    Assert-History $appointment '1:1,2:1,3:1'
    Start-TestService 'api-gateway' 8080 $null ''

    $stage = 'isolated patient login and registration'
    $tokenA = (Invoke-PatientAuth 'login' 'sanjay@example.test' $passwordA '').accessToken
    $apiWritesMayHaveRun = $true
    $registration = Invoke-PatientAuth 'register' 'vardhan@gmail.com' $passwordB 'vardhan'
    if ($registration.role -ne 'PATIENT') { throw 'Registration did not yield PATIENT.' }
    $patientB = Get-PatientFixture 'vardhan@gmail.com' 'vardhan'
    $tokenB = (Invoke-PatientAuth 'login' 'vardhan@gmail.com' $passwordB '').accessToken
    if (!$tokenA -or !$tokenB) { throw 'Missing bearer token.' }

    $stage = 'AppointmentMySqlTests'
    $inputs = @{
        APPOINTMENT_MYSQL_TESTS = 'true'
        APPOINTMENT_MYSQL_TEST_BASE_URL = $gateway
        APPOINTMENT_MYSQL_TEST_PATIENT_A_TOKEN = $tokenA
        APPOINTMENT_MYSQL_TEST_PATIENT_B_TOKEN = $tokenB
        APPOINTMENT_MYSQL_TEST_ORIGINAL_SLOT = $slots[0]
        APPOINTMENT_MYSQL_TEST_TARGET_SLOT = $slots[1]
        APPOINTMENT_MYSQL_TEST_BOOK_A_KEY = $testKeys[0]
        APPOINTMENT_MYSQL_TEST_BOOK_B_KEY = $testKeys[1]
        APPOINTMENT_MYSQL_TEST_TARGET_BOOK_KEY = $testKeys[2]
        APPOINTMENT_MYSQL_TEST_MOVE_KEY = $testKeys[3]
    }
    $previous = @{}
    Push-Location $root
    try {
        foreach ($name in $inputs.Keys) {
            $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
            [Environment]::SetEnvironmentVariable($name, $inputs[$name], 'Process')
        }
        & $maven '-pl' 'appointment-service' '-Dtest=AppointmentMySqlTests' 'test' | Out-Host
        if ($LASTEXITCODE -ne 0) { throw 'Maven test failed.' }
        $report = Join-Path $root 'appointment-service/target/surefire-reports/TEST-com.medislot.appointment.AppointmentMySqlTests.xml'
        [xml] $result = Get-Content -LiteralPath $report -Raw
        if ($result.testsuite.tests -ne '1' -or $result.testsuite.failures -ne '0' -or
            $result.testsuite.errors -ne '0' -or $result.testsuite.skipped -ne '0') {
            throw 'Expected one passing test and no skips.'
        }
    } finally {
        foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
        Pop-Location
    }

    $stage = 'final reservation and receipt checks'
    $after = [int](Read-TestSql $appointment $cancelled)
    if ($after -ne ($before + 3)) { throw 'Expected three new cancelled history rows.' }
    $available = Read-TestSql $appointment @"
SELECT COUNT(*) FROM appointment_slots s WHERE s.slot_id IN ($slotFilter)
  AND s.slot_status = 'AVAILABLE' AND s.schedule_retired = 0
  AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.reserved_slot_id = s.slot_id);
"@
    if ($available -ne '2') { throw 'Expected both slots released with no active reservation.' }
    $receipts = Read-TestSql $appointment @"
SELECT COUNT(*) FROM appointment_receipts r JOIN appointments a
  ON a.appointment_id = JSON_UNQUOTE(JSON_EXTRACT(r.response_json, '$.id'))
WHERE a.slot_id IN ($slotFilter) AND a.doctor_id = '$doctorId'
  AND a.patient_id IN ('$($patientA.PatientId)', '$($patientB.PatientId)')
  AND a.appointment_status = 'CANCELLED' AND a.cancelled_at IS NOT NULL AND a.reserved_slot_id IS NULL
  AND JSON_UNQUOTE(JSON_EXTRACT(r.response_json, '$.status')) = 'CONFIRMED'
  AND JSON_UNQUOTE(JSON_EXTRACT(r.response_json, '$.consultationFee')) = '800.00'
  AND JSON_UNQUOTE(JSON_EXTRACT(r.response_json, '$.currency')) = 'INR'
  AND (r.receipt_key IN (SHA2(CONCAT('$($patientA.UserId)', ':', '$($testKeys[0])'),256),
                        SHA2(CONCAT('$($patientB.UserId)', ':', '$($testKeys[1])'),256))
       AND r.request_input = 'BOOK:$($slots[0])'
    OR r.receipt_key IN (SHA2(CONCAT('$($patientA.UserId)', ':', '$($testKeys[2])'),256),
                        SHA2(CONCAT('$($patientB.UserId)', ':', '$($testKeys[2])'),256))
       AND r.request_input = 'BOOK:$($slots[1])'
    OR r.receipt_key IN (SHA2(CONCAT('$($patientA.UserId)', ':', '$($testKeys[3])'),256),
                        SHA2(CONCAT('$($patientB.UserId)', ':', '$($testKeys[3])'),256))
       AND r.request_input = CONCAT('RESCHEDULE:', a.appointment_id, ':$($slots[1])'));
"@
    if ($receipts -ne '4' -or (Read-TestSql $appointment 'SELECT COUNT(*) FROM appointment_receipts;') -ne '4') {
        throw 'Expected four durable receipts linked to the cancelled history.'
    }
    Write-Host 'PASS: one MySQL-backed test, both slots released, three new cancelled appointments, four durable receipts.'
    $exitCode = 0
} catch {
    Write-Host "FAIL during $stage."
    $reason = $_.Exception.Message
    if ($reason -match '^(Server identity mismatch|Unexpected |Missing |Expected |Both approved slots|Patient B |Passwords cannot|Password confirmation|A required masked|Ports 8080|MySQL |Maven test failed|Suppl[y]|The isolated instance|Use the dedicated|(?:patient-service|doctor-service|appointment-service|api-gateway) (?:exited|health check))') {
        Write-Host $reason
    } elseif ($_.Exception -is [System.Net.WebException] -and $_.Exception.Response) {
        Write-Host "HTTP request failed with status $([int]$_.Exception.Response.StatusCode)."
    }
    if ($apiWritesMayHaveRun) {
        Write-Host 'Inspect the isolated target before retrying. Earlier write API calls may have committed.'
    } elseif ($migrationMayHaveRun) {
        Write-Host 'Inspect the isolated Flyway history before retrying. V3 may have been applied.'
    } elseif ($CheckOnly -or $stage -eq 'isolated MySQL connection and fixture preflight') {
        Write-Host 'Read-only preflight performed no database writes or API calls.'
    }
} finally {
    for ($i = $services.Count - 1; $i -ge 0; $i--) {
        try { Stop-OwnedProcess $services[$i] }
        catch { Write-Host 'A verifier service did not stop.'; $exitCode = 1 }
        finally { $services[$i].Dispose() }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
}
exit $exitCode
