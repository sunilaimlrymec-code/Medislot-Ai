[CmdletBinding()]
param(
    [Parameter(Mandatory)][DateTimeOffset] $SlotStart,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9-]{1,128}$')][string] $BookingKey,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9-]{1,128}$')][string] $PaymentKeyA,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9-]{1,128}$')][string] $PaymentKeyB,
    [string] $MySqlPath = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
Add-Type -AssemblyName System.Net.Http

$uuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
$memory = '--protocol=MEMORY --shared-memory-base-name=MediSlotPhase6Setup --user=root'
$tcp = '--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED'
$patient = @{ Schema = 'medislot_phase6_patient'; User = 'medislot_p6_patient'; Prefix = 'PATIENT' }
$doctor = @{ Schema = 'medislot_phase6_doctor'; User = 'medislot_p6_doctor'; Prefix = 'DOCTOR' }
$appointment = @{ Schema = 'medislot_phase6_appointment'; User = 'medislot_p6_appointment'; Prefix = 'APPOINTMENT' }
$migration = @{ Schema = $appointment.Schema; User = 'medislot_p6_migration' }
$billing = @{ Schema = 'medislot_phase7_billing'; User = 'medislot_p7_billing'; Prefix = 'BILLING' }
$billMigration = @{ Schema = $billing.Schema; User = 'medislot_p7_bill_migrate' }
$gateway = 'http://127.0.0.1:8080/api/v1'
$billUrl = 'http://127.0.0.1:8084'
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$services = [Collections.Generic.List[Diagnostics.Process]]::new()
$handler = [Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$handler.UseProxy = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.Timeout = [TimeSpan]::FromSeconds(15)
$uuidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$stage = 'local prerequisites'
$approved = $false
$exitCode = 1

function Read-Secret([string] $prompt) {
    $value = Read-Host $prompt -AsSecureString
    $secrets.Add($value)
    if (!$value.Length) { throw 'A required masked value was empty.' }
    return $value
}

function Read-Sql($account, [string] $sql) {
    $connection = "$tcp --user=$($account.User) --database=$($account.Schema)"
    Invoke-MySqlQuery $mysql $connection $account.Secret "START TRANSACTION READ ONLY; $sql COMMIT;"
}

function Confirm-Account($account, [string] $history = '', [switch] $IdentityVerified) {
    if (!$IdentityVerified) {
        $expected = @($uuid, '3307', $account.Schema, "$($account.User)@127.0.0.1") -join [char]9
        if ((Read-Sql $account 'SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER();') -cne $expected) {
            throw "Unexpected isolated account identity for $($account.User)."
        }
    }
    $quote = [regex]::Escape([string][char]96) + '?'
    $scoped = ' ON ' + $quote + [regex]::Escape($account.Schema) + $quote + '\.\* TO '
    $found = $false
    foreach ($grant in ((Read-Sql $account 'SHOW GRANTS;') -split '\r?\n')) {
        if ($grant -match '^GRANT USAGE ON \*\.\* TO ' -and $grant -notmatch 'WITH GRANT OPTION') { continue }
        if ($grant -match 'WITH GRANT OPTION' -or ($grant -replace '\\_', '_') -notmatch $scoped) {
            throw "Unexpected grants for $($account.User)."
        }
        $found = $true
    }
    if (!$found) { throw "Missing schema grant for $($account.User)." }
    if ($history) {
        $actual = Read-Sql $account "SELECT GROUP_CONCAT(CONCAT(COALESCE(version,'none'),':',success) ORDER BY installed_rank) FROM flyway_schema_history;"
        if ($actual -cne $history) { throw "Unexpected Flyway history for $($account.Schema)." }
    }
}

function Start-App([string] $module, [int] $port, $account = $null, $migrator = $null, [int] $target = 0) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    $flyway = if ($migrator) {
        "--spring.flyway.enabled=true --spring.flyway.target=$target --spring.flyway.baseline-on-migrate=false"
    } else { '--spring.flyway.enabled=false' }
    $arguments = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port={1} {2}' -f $jar, $port, $flyway
    $info = New-ExecutableStartInfo $java $arguments
    $child = $info.EnvironmentVariables
    $child['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    $child['PATIENT_SERVICE_URL'] = 'http://127.0.0.1:8081'
    $child['DOCTOR_SERVICE_URL'] = 'http://127.0.0.1:8082'
    $child['APPOINTMENT_SERVICE_URL'] = 'http://127.0.0.1:8083'
    $child['BILLING_SERVICE_URL'] = $billUrl
    $child['APPOINTMENT_BILLING_DELIVERY_ENABLED'] = if ($module -eq 'appointment-service') { 'true' } else { 'false' }
    foreach ($name in 'DOCTOR_IDENTITY_TOKEN','DOCTOR_PUBLICATION_TOKEN','APPOINTMENT_BILLING_TOKEN') { $child.Remove($name) }
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    if ($module -in @('patient-service','doctor-service')) { Set-ChildPassword $info 'DOCTOR_IDENTITY_TOKEN' $identityToken }
    if ($module -in @('doctor-service','appointment-service')) { Set-ChildPassword $info 'DOCTOR_PUBLICATION_TOKEN' $publicationToken }
    if ($module -in @('appointment-service','billing-service')) { Set-ChildPassword $info 'APPOINTMENT_BILLING_TOKEN' $billingToken }
    if ($account) {
        $prefix = $account.Prefix
        $child["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3307/$($account.Schema)?sslMode=REQUIRED"
        $child["${prefix}_DB_USERNAME"] = $account.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $account.Secret
    }
    if ($migrator) {
        $child['SPRING_FLYWAY_URL'] = $child["${prefix}_DB_URL"]
        $child['SPRING_FLYWAY_USER'] = $migrator.User
        Set-ChildPassword $info 'SPRING_FLYWAY_PASSWORD' $migrator.Secret
    }
    $process = [Diagnostics.Process]::Start($info)
    $services.Add($process)
    $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
    $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    do {
        if ($process.HasExited) { throw "$module exited during startup (exit $($process.ExitCode))." }
        try {
            $health = Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { return $process }
        } catch { }
        Start-Sleep -Milliseconds 500
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$module health check timed out."
}

function New-Request([string] $method, [string] $url, [string] $token = '', $body = $null, [string] $key = '') {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), $url)
    if ($token) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $token) }
    if ($key) { $request.Headers.Add('Idempotency-Key', $key) }
    if ($null -ne $body) {
        $request.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Compress), [Text.Encoding]::UTF8, 'application/json')
    }
    return $request
}

function Invoke-Api([string] $method, [string] $url, [int] $expected, [string] $token = '', $body = $null, [string] $key = '') {
    $request = New-Request $method $url $token $body $key
    try {
        $response = $http.SendAsync($request).GetAwaiter().GetResult()
        try {
            $status = [int]$response.StatusCode
            if ($status -ne $expected) { throw "$method $(([Uri]$url).AbsolutePath) returned HTTP $status, expected $expected." }
            if ($response.IsSuccessStatusCode -and $status -ne 204) {
                return $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
            }
        } finally { $response.Dispose() }
    } finally { $request.Dispose() }
}

function Get-Login([string] $email, [Security.SecureString] $secret) {
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try {
        $login = Invoke-Api POST "$gateway/auth/login" 200 -body @{
            email = $email; password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
        }
        if (!$login.accessToken -or $login.tokenType -ne 'Bearer') { throw 'Unexpected application login response.' }
        return $login.accessToken
    } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
}

function Wait-State([scriptblock] $condition, [int] $seconds) {
    $deadline = [DateTime]::UtcNow.AddSeconds($seconds)
    do {
        if (& $condition) { return }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'The expected database state did not appear before the timeout.'
}

try {
    if ($PaymentKeyA -eq $PaymentKeyB -or $BookingKey -in @($PaymentKeyA, $PaymentKeyB)) { throw 'Use three distinct approved keys.' }
    $start = $SlotStart.UtcDateTime
    $end = $start.AddMinutes(5)
    if ($start.Ticks % [TimeSpan]::FromMinutes(5).Ticks -ne 0 -or $start.Date -ne $end.Date -or
        $start -lt [DateTime]::UtcNow.AddMinutes(4) -or $start -gt [DateTime]::UtcNow.AddMinutes(20)) {
        throw 'Use an approved five-minute aligned slot starting 4 to 20 minutes from launch and ending on the same UTC date.'
    }
    $mysql = (Get-Item -LiteralPath $MySqlPath).FullName
    $preferredJava = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { '' }
    $java = Resolve-Executable 'java.exe' $preferredJava
    if (netstat -ano -p tcp | Select-String ':(8080|8081|8082|8083|8084)\s+\S+\s+LISTENING') {
        throw 'Ports 8080 through 8084 must be free.'
    }
    foreach ($name in 'patient-service','doctor-service','appointment-service','billing-service','api-gateway') {
        if (!(Test-Path -LiteralPath (Join-Path $root "$name/target/$name-1.0.0-SNAPSHOT.jar") -PathType Leaf)) {
            throw "Missing packaged JAR for $name."
        }
    }
    if (!(netstat -ano -p tcp | Select-String '\s127\.0\.0\.1:3307\s+\S+\s+LISTENING')) {
        throw 'The existing isolated MySQL listener on port 3307 is required.'
    }

    # Live checks and writes are intentionally separated by an explicit approval phrase.
    $stage = 'read-only isolated identity, migration histories and fixtures'
    $rootSecret = Read-Secret 'Existing isolated MySQL root password'
    Assert-IsolatedRoot $mysql $memory $rootSecret $uuid $mainUuid $data
    $rootCheck = @"
START TRANSACTION READ ONLY;
SELECT @@general_log, @@slow_query_log, @@log_bin,
 (SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='$($billing.Schema)'),
 (SELECT COUNT(*) FROM mysql.user WHERE User IN ('$($billing.User)','$($billMigration.User)'));
COMMIT;
"@
    if ((Invoke-MySqlQuery $mysql $memory $rootSecret $rootCheck) -cne (@(0,0,0,0,0) -join [char]9)) {
        throw 'Unexpected isolated logging settings, Billing schema or Billing accounts. Inspect before proceeding.'
    }
    foreach ($account in @($patient, $doctor, $appointment, $migration)) {
        $stage = "isolated preflight for $($account.User)"
        $account.Secret = Read-Secret "Existing isolated MySQL password for $($account.User)"
        $history = if ($account.User -eq $patient.User) { '1:1' }
                   elseif ($account.User -eq $doctor.User) { '1:1,2:1' }
                   else { '1:1,2:1,3:1' }
        try {
            Confirm-Account $account $history
        } catch {
            if ($account.User -cne $patient.User -or
                $_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
            $stage = 'guarded isolated patient password correction'
            $deadline = $start.AddMinutes(-2)
            if ([DateTime]::UtcNow -ge $deadline) { throw 'The approved slot is too close to start. No password change was made.' }
            $corrected = Reset-Phase6PatientPassword $mysql $uuid $mainUuid $patient $rootSecret $deadline
            if (!$corrected) {
                Write-Host 'Stopped before changing the isolated patient password.'
                return
            }
            $patient.Secret = $corrected
            $stage = "isolated preflight for $($patient.User)"
            Confirm-Account $patient $history -IdentityVerified
        }
    }
    $stage = 'read-only isolated fixture checks'
    $patients = Read-Sql $patient @"
SELECT COUNT(*) FROM users u JOIN patients p ON p.user_id=u.user_id
WHERE u.active=1 AND u.role='PATIENT' AND
 ((BINARY u.email='sanjay@example.test' AND BINARY p.full_name='Sanjay') OR
  (BINARY u.email='vardhan@gmail.com' AND BINARY p.full_name='vardhan'));
"@
    $doctorRow = Read-Sql $doctor "SELECT doctor_id,user_id FROM doctors WHERE BINARY full_name='Dr. Shreyas Kulkarni' AND consultation_fee=800.00 AND active=1;"
    $doctorId, $doctorUser = $doctorRow -split [char]9
    if ($patients -ne '2' -or $doctorId -cnotmatch $uuidPattern -or $doctorUser -cnotmatch $uuidPattern) {
        throw 'Unexpected approved patient or doctor fixtures.'
    }
    $doctorEmail = Read-Sql $patient "SELECT email FROM users WHERE user_id='$doctorUser' AND role='DOCTOR' AND active=1;"
    if (!$doctorEmail -or $doctorEmail -match '[\r\n]') { throw 'Unexpected doctor login fixture.' }
    $windowStart = $start.ToString('yyyy-MM-dd HH:mm:ss', [Globalization.CultureInfo]::InvariantCulture)
    $windowEnd = $end.ToString('yyyy-MM-dd HH:mm:ss', [Globalization.CultureInfo]::InvariantCulture)
    if ((Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_status='COMPLETED';") -ne '0' -or
        (Read-Sql $appointment "SELECT COUNT(*) FROM appointment_slots WHERE doctor_id='$doctorId' AND start_at<'$windowEnd' AND end_at>'$windowStart';") -ne '0' -or
        (Read-Sql $doctor "SELECT COUNT(*) FROM pending_schedule_changes WHERE doctor_id='$doctorId' AND command_id IS NOT NULL;") -ne '0') {
        throw 'Unexpected completed appointments, overlapping slots, or unresolved schedule publication.'
    }
    # Appointment receipts key on the authenticated user's ID and the supplied operation key.
    $sanjayUser = Read-Sql $patient "SELECT user_id FROM users WHERE BINARY email='sanjay@example.test' AND role='PATIENT' AND active=1;"
    if ($sanjayUser -cnotmatch $uuidPattern -or
        (Read-Sql $appointment "SELECT COUNT(*) FROM appointment_receipts WHERE receipt_key=SHA2(CONCAT('$sanjayUser',':','$BookingKey'),256);") -ne '0') {
        throw 'Unexpected previously used booking key or patient identity.'
    }

    $stage = 'approval and masked credentials'
    Write-Host "PASS: authenticated isolated UUID $uuid and existing Flyway histories."
    Write-Host "Billing schema $($billing.Schema), runtime $($billing.User), migrator $($billMigration.User), TLS accounts at 127.0.0.1."
    Write-Host "Slot $($start.ToString('u')) to $($end.ToString('u')); booking key $BookingKey; payment keys $PaymentKeyA and $PaymentKeyB."
    Write-Host 'This run creates the approved Billing schema/accounts, applies Billing V1/V2 and Appointment V4, and retains the new schedule, appointment and paid bill.'
    if ((Read-Host 'Type VERIFY PHASE7 ISOLATED to approve these isolated writes') -cne 'VERIFY PHASE7 ISOLATED') { return }
    $billing.Secret = Read-Secret "Approved new password for $($billing.User)"
    $billMigration.Secret = Read-Secret "Approved new password for $($billMigration.User)"
    $signingKey = Read-Secret 'Existing approved isolated JWT signing key'
    $identityToken = Read-Secret 'Existing Doctor identity token'
    $publicationToken = Read-Secret 'Existing Doctor publication token'
    $billingToken = Read-Secret 'Approved independent Appointment-to-Billing token'
    $sanjaySecret = Read-Secret 'Existing Sanjay login password'
    $vardhanSecret = Read-Secret 'Existing vardhan login password'
    $doctorSecret = Read-Secret 'Existing assigned doctor login password'
    if ($start -lt [DateTime]::UtcNow.AddMinutes(2)) { throw 'The approved slot is too close to start. No Billing schema or appointment writes have run.' }
    $tokenPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($billingToken)
    try {
        $tokenText = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($tokenPointer)
        if ($tokenText -cnotmatch '^[A-Za-z0-9_~+./=-]{32,}$') {
            throw 'Use an approved Billing bearer token of at least 32 valid bearer characters.'
        }
    } finally { $tokenText = $null; [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($tokenPointer) }

    $stage = 'isolated Billing schema and scoped accounts'
    Assert-IsolatedRoot $mysql $memory $rootSecret $uuid $mainUuid $data
    $runtimeLiteral = Password-Literal $billing.Secret
    $migrationLiteral = Password-Literal $billMigration.Secret
    try {
        $approved = $true
        $null = Invoke-MySqlQuery $mysql $memory $rootSecret @"
SET SESSION sql_mode='NO_BACKSLASH_ESCAPES';
CREATE DATABASE $($billing.Schema) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER '$($billing.User)'@'127.0.0.1' IDENTIFIED BY $runtimeLiteral REQUIRE SSL;
CREATE USER '$($billMigration.User)'@'127.0.0.1' IDENTIFIED BY $migrationLiteral REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE ON $($billing.Schema).* TO '$($billing.User)'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES ON $($billing.Schema).* TO '$($billMigration.User)'@'127.0.0.1';
"@
    } finally { $runtimeLiteral = $null; $migrationLiteral = $null }
    Confirm-Account $billing
    Confirm-Account $billMigration

    $stage = 'isolated migration, service startup and existing fixture logins'
    $billingProcess = Start-App 'billing-service' 8084 $billing $billMigration 2
    Confirm-Account $billing '1:1,2:1'
    $null = Start-App 'appointment-service' 8083 $appointment $migration 4
    Confirm-Account $appointment '1:1,2:1,3:1,4:1'
    $null = Start-App 'patient-service' 8081 $patient
    $null = Start-App 'doctor-service' 8082 $doctor
    $null = Start-App 'api-gateway' 8080
    $loginAt = [DateTime]::UtcNow
    $owner = Get-Login 'sanjay@example.test' $sanjaySecret
    $other = Get-Login 'vardhan@gmail.com' $vardhanSecret
    $assigned = Get-Login $doctorEmail $doctorSecret

    $stage = 'schedule publication, booking and early completion rejection'
    if ($start -lt [DateTime]::UtcNow.AddSeconds(30)) { throw 'The approved slot is too close to start. No schedule or appointment was created.' }
    $culture = [Globalization.CultureInfo]::InvariantCulture
    $schedule = Invoke-Api POST "$gateway/doctors/$doctorId/schedule" 201 $assigned @{
        date = $start.ToString('yyyy-MM-dd', $culture)
        startTime = $start.ToString('HH:mm', $culture)
        endTime = $end.ToString('HH:mm', $culture)
        timeZone = 'UTC'
        slotDurationMinutes = 5
    }
    if ($schedule.publicationStatus -cne 'PUBLISHED' -or $schedule.scheduleId -cnotmatch $uuidPattern) {
        throw 'Unexpected schedule publication result.'
    }
    $slotId = Read-Sql $appointment "SELECT slot_id FROM appointment_slots WHERE doctor_id='$doctorId' AND source_schedule_id='$($schedule.scheduleId)' AND start_at='$windowStart' AND end_at='$windowEnd' AND slot_status='AVAILABLE';"
    if ($slotId -cnotmatch $uuidPattern) { throw 'Unexpected published slot.' }
    $booked = Invoke-Api POST "$gateway/appointments" 201 $owner @{ slotId = $slotId } $BookingKey
    $id = $booked.id
    if ($id -cnotmatch $uuidPattern -or $booked.patientId -cnotmatch $uuidPattern -or $booked.doctorId -cne $doctorId -or
        $booked.slotId -cne $slotId -or $booked.status -cne 'CONFIRMED' -or $booked.currency -cne 'INR' -or
        [decimal]$booked.consultationFee -ne 800 -or ([DateTimeOffset]$booked.endsAt).UtcDateTime -ne $end) {
        throw 'Unexpected booking result.'
    }
    $completeUrl = "$gateway/appointments/$id/complete"
    Invoke-Api POST $completeUrl 409 $assigned
    if ((Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '0') {
        throw 'Billing created a bill before completion.'
    }
    Write-Host "PASS: appointment $id booked; early completion rejected and no bill exists. Waiting until $($end.ToString('u'))."
    Stop-OwnedProcess $billingProcess
    while ([DateTime]::UtcNow -le $end.AddSeconds(1)) { Start-Sleep -Seconds 2 }

    $stage = 'completion with Billing down and durable retry'
    if ($loginAt.AddMinutes(11) -lt [DateTime]::UtcNow) {
        $owner = Get-Login 'sanjay@example.test' $sanjaySecret
        $other = Get-Login 'vardhan@gmail.com' $vardhanSecret
        $assigned = Get-Login $doctorEmail $doctorSecret
    }
    $done = Invoke-Api POST $completeUrl 200 $assigned
    if ($done.status -cne 'COMPLETED') { throw 'Appointment completion returned unexpected state.' }
    Wait-State { (Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND appointment_status='COMPLETED' AND bill_delivered_at IS NULL AND bill_retry_at IS NOT NULL;") -eq '1' } 35
    $null = Start-App 'billing-service' 8084 $billing
    Wait-State { (Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND bill_delivered_at IS NOT NULL AND bill_retry_at IS NULL;") -eq '1' } 95

    $stage = 'bill snapshot, duplicate prevention and access'
    $bill = Invoke-Api GET "$gateway/bills/$id" 200 $owner
    if ($bill.id -cne $id -or $bill.appointmentId -cne $id -or $bill.patientId -cne $booked.patientId -or
        $bill.doctorId -cne $doctorId -or $bill.currency -cne 'INR' -or $bill.status -cne 'PENDING' -or
        [decimal]$bill.amount -ne [decimal]$booked.consultationFee -or [decimal]$bill.consultationFee -ne [decimal]$booked.consultationFee) {
        throw 'Unexpected bill snapshot.'
    }
    $issue = @{ patientId = $booked.patientId; doctorId = $doctorId; consultationFee = [decimal]$booked.consultationFee; currency = 'INR' }
    Invoke-Api PUT "$billUrl/internal/v1/bills/$id" 401 $owner $issue
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($billingToken)
    try {
        Invoke-Api PUT "$billUrl/internal/v1/bills/$id" 204 ([Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)) $issue
    } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
    if ((Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '1') {
        throw 'Billing did not preserve a single bill on duplicate delivery.'
    }
    $history = Invoke-Api GET "$gateway/bills" 200 $owner
    $otherHistory = Invoke-Api GET "$gateway/bills" 200 $other
    if ($history.totalElements -ne 1 -or $history.items[0].id -cne $id -or $otherHistory.totalElements -ne 0) {
        throw 'Unexpected patient billing history.'
    }
    Invoke-Api GET "$gateway/bills/$id" 404 $other
    Invoke-Api GET "$gateway/bills/$id" 403 $assigned

    $stage = 'concurrent payment and replay'
    $paymentUrl = "$gateway/bills/$id/payments"
    Invoke-Api POST $paymentUrl 404 $other -key $PaymentKeyA
    $first = New-Request POST $paymentUrl $owner -key $PaymentKeyA
    $second = New-Request POST $paymentUrl $owner -key $PaymentKeyB
    try {
        $firstTask = $http.SendAsync($first)
        $secondTask = $http.SendAsync($second)
        $firstResponse = $firstTask.GetAwaiter().GetResult()
        try {
            $secondResponse = $secondTask.GetAwaiter().GetResult()
            try {
                $statuses = @([int]$firstResponse.StatusCode, [int]$secondResponse.StatusCode)
                if (201 -notin $statuses -or 409 -notin $statuses) {
                    throw "Concurrent payments returned HTTP $($statuses -join ' and '), expected 201 and 409."
                }
                $winningKey, $winner = if ($statuses[0] -eq 201) { $PaymentKeyA, $firstResponse } else { $PaymentKeyB, $secondResponse }
                $paid = $winner.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
            } finally { $secondResponse.Dispose() }
        } finally { $firstResponse.Dispose() }
    } finally { $first.Dispose(); $second.Dispose() }
    $replay = Invoke-Api POST $paymentUrl 201 $owner -key $winningKey
    if ($paid.id -cne $id -or $paid.status -cne 'PAID' -or !$paid.paidAt -or
        $replay.paidAt -ne $paid.paidAt -or $replay.status -cne 'PAID' -or [decimal]$replay.amount -ne [decimal]$bill.amount) {
        throw 'Unexpected payment replay result.'
    }

    $stage = 'final isolated database consistency'
    $billCount = Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE bill_id='$id' AND appointment_id='$id' AND payment_status='PAID' AND paid_at IS NOT NULL AND total_amount=800.00 AND consultation_fee=800.00 AND payment_key_hash=SHA2('$winningKey',256);"
    $appointmentCount = Read-Sql $appointment @"
SELECT COUNT(*) FROM appointments a JOIN appointment_slots s ON s.slot_id=a.slot_id
WHERE a.appointment_id='$id' AND a.appointment_status='COMPLETED' AND a.consultation_fee=800.00
AND a.reserved_slot_id='$slotId' AND s.slot_status='BOOKED' AND s.schedule_retired=0
AND a.bill_delivered_at IS NOT NULL AND a.bill_retry_at IS NULL;
"@
    if ($billCount -ne '1' -or $appointmentCount -ne '1' -or (Read-Sql $billing 'SELECT COUNT(*) FROM bills;') -ne '1') {
        throw 'Unexpected final reservation, delivery or payment state.'
    }
    Confirm-Account $appointment '1:1,2:1,3:1,4:1'
    Confirm-Account $billing '1:1,2:1'
    Write-Host "PASS: Phase 7.1 isolated UUID $uuid, appointment $id, one paid INR bill, one winning payment, and durable retry verified."
    $exitCode = 0
} catch {
    $reason = $_.Exception.Message
    if ($reason -match '^(MySQL |Unexpected |Server identity mismatch|Fixture validation|A required |Missing |Ports |Use |The existing |The expected |The approved |Password|Passwords |(?:GET|PUT|POST) /|(?:patient|doctor|appointment|billing)-service |api-gateway |Billing |Appointment |Concurrent )') {
        Write-Host "FAIL during ${stage}. $reason"
    } else { Write-Host "FAIL during ${stage} ($($_.Exception.GetType().Name))." }
    if ($approved) { Write-Host 'Isolated changes may have committed. Inspect the current state before another run.' }
} finally {
    for ($i = $services.Count - 1; $i -ge 0; $i--) {
        $process = $services[$i]
        try { Stop-OwnedProcess $process } catch { Write-Host "Failed to stop verifier PID $($process.Id)."; $exitCode = 1 }
        finally { $process.Dispose() }
    }
    $http.Dispose()
    foreach ($secret in $secrets) { $secret.Dispose() }
}
exit $exitCode
