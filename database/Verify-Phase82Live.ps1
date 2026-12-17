param(
    [Parameter(Mandatory)][DateTimeOffset] $SlotStart,
    [Parameter(Mandatory)][DateTimeOffset] $SlotEnd,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9-]{1,128}$')][string] $BookingKey
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
Add-Type -AssemblyName System.Net.Http
$dir = Join-Path $root '.local-kafka'
$evidence = Join-Path $dir 'phase-8.2.log'
$java = Resolve-Executable 'java.exe' 'C:\Program Files\Java\jdk-25.0.2\bin\java.exe'
$mysql = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
$uuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
$memory = '--protocol=MEMORY --shared-memory-base-name=MediSlotPhase6Setup --user=root'
$tcp = '--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED'
$patient = @{ Schema = 'medislot_phase6_patient'; User = 'medislot_p6_patient'; Prefix = 'PATIENT' }
$doctor = @{ Schema = 'medislot_phase6_doctor'; User = 'medislot_p6_doctor'; Prefix = 'DOCTOR' }
$appointment = @{ Schema = 'medislot_phase6_appointment'; User = 'medislot_p6_appointment'; Prefix = 'APPOINTMENT' }
$billing = @{ Schema = 'medislot_phase7_billing'; User = 'medislot_p7_billing'; Prefix = 'BILLING' }
$gateway = 'http://127.0.0.1:8080/api/v1'
$endpoint = '127.0.0.1:9092'
$dist = Join-Path $dir 'kafka_2.13-4.4.0'
$cp = Join-Path $dist 'libs/*'
$topic = 'appointment.completed'
$uuidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$services = [Collections.Generic.List[Diagnostics.Process]]::new()
$handler = [Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$handler.UseProxy = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.Timeout = [TimeSpan]::FromSeconds(15)
$stage = 'preflight'
$brokerStopped = $false
$start = $SlotStart.UtcDateTime
$end = $SlotEnd.UtcDateTime

function Evidence([string] $message) {
    $line = "$(Get-Date -Format o) $message"
    Add-Content -LiteralPath $evidence -Value $line
    Write-Host $line
}

function Assert-Timing {
    if ($end -ne $start.AddMinutes(5) -or $start.Date -ne $end.Date -or
        $start.Ticks % [TimeSpan]::FromMinutes(5).Ticks -ne 0 -or $start -le [DateTime]::UtcNow.AddMinutes(2)) {
        throw 'The approved five-minute window is invalid or starts in two minutes or less. Request a new time.'
    }
}

function Start-App([string] $module, [int] $port, $account = $null) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    $argsText = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port={1} --spring.flyway.enabled=false' -f $jar,$port
    $info = New-ExecutableStartInfo $java $argsText
    $child = $info.EnvironmentVariables
    $child['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    $child['PATIENT_SERVICE_URL'] = 'http://127.0.0.1:8081'
    $child['DOCTOR_SERVICE_URL'] = 'http://127.0.0.1:8082'
    $child['APPOINTMENT_SERVICE_URL'] = 'http://127.0.0.1:8083'
    $child['BILLING_SERVICE_URL'] = 'http://127.0.0.1:8084'
    $child['MEDISLOT_BILLING_DELIVERY_MODE'] = 'kafka'
    $child['SPRING_KAFKA_BOOTSTRAP_SERVERS'] = $endpoint
    $child['APPOINTMENT_BILLING_DELIVERY_ENABLED'] = if ($module -eq 'appointment-service') { 'true' } else { 'false' }
    foreach ($name in 'DOCTOR_IDENTITY_TOKEN','DOCTOR_PUBLICATION_TOKEN','APPOINTMENT_BILLING_TOKEN') { $child.Remove($name) }
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    if ($module -in @('patient-service','doctor-service')) { Set-ChildPassword $info 'DOCTOR_IDENTITY_TOKEN' $identityToken }
    if ($module -in @('doctor-service','appointment-service')) { Set-ChildPassword $info 'DOCTOR_PUBLICATION_TOKEN' $publicationToken }
    if ($account) {
        $prefix = $account.Prefix
        $child["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3307/$($account.Schema)?sslMode=REQUIRED"
        $child["${prefix}_DB_USERNAME"] = $account.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $account.Secret
    }
    $p = [Diagnostics.Process]::Start($info)
    $services.Add($p)
    foreach ($stream in @(@($p.StandardOutput.BaseStream,'stdout'),@($p.StandardError.BaseStream,'stderr'))) {
        $file = [IO.File]::Open((Join-Path $dir "$module-$($p.Id).$($stream[1]).log"), 'Create', 'Write', 'Read')
        $logs.Add(@{ Stream = $file; Copy = $stream[0].CopyToAsync($file) })
    }
    Wait-State {
        if ($p.HasExited) { throw "$module exited during startup. See its process logs." }
        try { (Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2).status -eq 'UP' } catch { $false }
    } 70
    return $p
}

function Get-TopicEnd {
    $rows = @(& $java -cp $cp org.apache.kafka.tools.GetOffsetShell --bootstrap-server $endpoint --topic $topic --time latest)
    $line = $rows | Where-Object { $_ -match '^appointment\.completed:0:\d+$' }
    if ($LASTEXITCODE -or !$line) { throw 'Kafka topic end offset lookup failed.' }
    [long]($line.Split(':')[2])
}

function Confirm-Group([long] $offset) {
    $rows = @(& $java -cp $cp org.apache.kafka.tools.consumer.group.ConsumerGroupCommand --bootstrap-server $endpoint --describe --group medislot-billing)
    if ($LASTEXITCODE) { return $false }
    $row = $rows | Where-Object { $_ -match '^medislot-billing\s+appointment\.completed\s+0\s+\d+' }
    if (!$row) { return $false }
    return [long](($row -split '\s+')[3]) -ge $offset
}

function Start-Broker {
    $opts = '-Xms512m -Xmx512m "-Dkafka.logs.dir={0}" "-Dlog4j2.configurationFile={1}/config/log4j2.yaml" -cp "{2}" kafka.Kafka "{0}/server.properties"' -f $dir,$dist,$cp
    $null = Start-Process -FilePath $java -ArgumentList $opts -WorkingDirectory $dir -WindowStyle Hidden
    $script:brokerStopped = $false
    Wait-State { [bool](netstat -ano -p tcp | Select-String '\s127\.0\.0\.1:9092\s+\S+\s+LISTENING') } 35
}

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



$logs = [Collections.Generic.List[hashtable]]::new()
try {
    Evidence "START Phase 8.2. Approved window $SlotStart through $SlotEnd. Booking key $BookingKey."
    Assert-Timing
    if (netstat -ano -p tcp | Select-String ':(8080|8081|8082|8083|8084)\s+\S+\s+LISTENING') { throw 'Application ports 8080–8084 must be free.' }
    $brokerRow = netstat -ano -p tcp | Select-String '\s127\.0\.0\.1:9092\s+\S+\s+LISTENING\s+(\d+)\s*$'
    if (!$brokerRow) { throw 'Expected Kafka listener is absent.' }
    $brokerPid = [int]$brokerRow.Matches[0].Groups[1].Value
    $broker = Get-Process -Id $brokerPid
    $brokerCommand = (Get-CimInstance Win32_Process -Filter "ProcessId=$brokerPid").CommandLine
    if (!$brokerCommand -or $brokerCommand -notlike "*kafka.Kafka*" -or $brokerCommand -notlike "*$dir*") { throw 'Cannot verify ownership of the Kafka listener.' }
    foreach ($account in @($patient,$doctor,$appointment,$billing)) {
        $stage = "isolated credential for $($account.User)"
        $account.Secret = Read-Secret "Existing isolated MySQL password for $($account.User)"
        try { Confirm-Account $account }
        catch {
            if ($_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
            Evidence "INFO: existing password rejected for $($account.User). Retrying only that account."
            $account.Secret = Read-Secret "Re-enter existing isolated MySQL password for $($account.User)"
            try { Confirm-Account $account }
            catch {
                if ($account -ne $patient -or $_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
                Assert-Timing
                $rootSecret = Read-Secret 'Existing isolated MySQL root password for guarded recovery'
                $corrected = Reset-Phase6PatientPassword $mysql $uuid $mainUuid $patient $rootSecret $start.AddMinutes(-2)
                if (!$corrected) { throw 'Existing Patient credential failed and recovery was not approved.' }
                $patient.Secret = $corrected
                Confirm-Account $patient
            }
        }
        Evidence "PASS: $($account.User) authenticated to the isolated server."
    }
    $stage = 'existing application credentials'
    $signingKey = Read-Secret 'Existing JWT signing key'
    $identityToken = Read-Secret 'Existing Doctor identity token'
    $publicationToken = Read-Secret 'Existing Doctor publication token'
    $sanjaySecret = Read-Secret 'Existing Sanjay login password'
    $doctorSecret = Read-Secret 'Existing assigned doctor login password'
    Assert-Timing

    $stage = 'read-only fixture and schedule preflight'
    $doctorId, $doctorUser = (Read-Sql $doctor "SELECT doctor_id,user_id FROM doctors WHERE BINARY full_name='Dr. Shreyas Kulkarni' AND consultation_fee=800.00 AND active=1;") -split "`t"
    $patientId, $patientUser = (Read-Sql $patient "SELECT p.patient_id,u.user_id FROM patients p JOIN users u ON u.user_id=p.user_id WHERE BINARY p.full_name='Sanjay' AND BINARY u.email='sanjay@example.test' AND u.active=1 AND u.role='PATIENT';") -split "`t"
    if (@($doctorId,$doctorUser,$patientId,$patientUser | Where-Object { $_ -notmatch $uuidPattern }).Count) { throw 'Approved fixture identifiers do not match.' }
    $doctorEmail = Read-Sql $patient "SELECT email FROM users WHERE user_id='$doctorUser' AND role='DOCTOR' AND active=1;"
    if (!$doctorEmail -or $doctorEmail -match '[\r\n]') { throw 'Doctor login fixture does not match.' }
    $ws = $start.ToString('yyyy-MM-dd HH:mm:ss')
    $we = $end.ToString('yyyy-MM-dd HH:mm:ss')
    if ((Read-Sql $appointment "SELECT COUNT(*) FROM appointment_slots WHERE doctor_id='$doctorId' AND start_at<'$we' AND end_at>'$ws';") -ne '0' -or
        (Read-Sql $doctor "SELECT COUNT(*) FROM pending_schedule_changes WHERE doctor_id='$doctorId' AND command_id IS NOT NULL;") -ne '0' -or
        (Read-Sql $appointment "SELECT COUNT(*) FROM appointment_receipts WHERE receipt_key=SHA2(CONCAT('$patientUser',':','$BookingKey'),256);") -ne '0' -or
        (Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_status='COMPLETED' AND bill_delivered_at IS NULL;") -ne '0') { throw 'Schedule overlap, pending publication, used booking key, or pre-existing outbox work.' }
    $before = Get-TopicEnd
    Evidence "PASS: isolated identity, scoped credentials, approved fixtures, timing and conflict checks. Baseline offset $before."

    $stage = 'application startup and login'
    $null = Start-App 'patient-service' 8081 $patient
    $null = Start-App 'doctor-service' 8082 $doctor
    $null = Start-App 'appointment-service' 8083 $appointment
    $billingProcess = Start-App 'billing-service' 8084 $billing
    $null = Start-App 'api-gateway' 8080
    $owner = Get-Login 'sanjay@example.test' $sanjaySecret
    $assigned = Get-Login $doctorEmail $doctorSecret

    $stage = 'schedule and booking'
    Assert-Timing
    $schedule = Invoke-Api POST "$gateway/doctors/$doctorId/schedule" 201 $assigned @{
        date = $start.ToString('yyyy-MM-dd'); startTime = $start.ToString('HH:mm')
        endTime = $end.ToString('HH:mm'); timeZone = 'UTC'; slotDurationMinutes = 5
    }
    if ($schedule.publicationStatus -cne 'PUBLISHED' -or $schedule.scheduleId -notmatch $uuidPattern) { throw 'Schedule did not publish.' }
    $slotId = Read-Sql $appointment "SELECT slot_id FROM appointment_slots WHERE doctor_id='$doctorId' AND source_schedule_id='$($schedule.scheduleId)' AND start_at='$ws' AND end_at='$we' AND slot_status='AVAILABLE';"
    if ($slotId -notmatch $uuidPattern) { throw 'Approved slot did not become available.' }
    $booked = Invoke-Api POST "$gateway/appointments" 201 $owner @{slotId=$slotId} $BookingKey
    $id = $booked.id
    if ($id -notmatch $uuidPattern -or $booked.patientId -cne $patientId -or $booked.doctorId -cne $doctorId -or
        $booked.slotId -cne $slotId -or $booked.status -cne 'CONFIRMED' -or $booked.currency -cne 'INR' -or
        [decimal]$booked.consultationFee -ne 800 -or ([DateTimeOffset]$booked.endsAt).UtcDateTime -ne $end) { throw 'Booking snapshot mismatch.' }
    Evidence "PASS: schedule $($schedule.scheduleId), slot $slotId, appointment $id booked with INR 800.00. Waiting until $SlotEnd."
    while ([DateTime]::UtcNow -lt $end.AddSeconds(1)) { Start-Sleep -Seconds 2 }
    $assigned = Get-Login $doctorEmail $doctorSecret

    $stage = 'Kafka outage and durable completion'
    Stop-OwnedProcess $billingProcess
    Stop-OwnedProcess $broker
    $brokerStopped = $true
    if (netstat -ano -p tcp | Select-String ':9092\s+\S+\s+LISTENING') { throw 'Kafka listener is still running.' }
    $done = Invoke-Api POST "$gateway/appointments/$id/complete" 200 $assigned
    if ($done.status -cne 'COMPLETED') { throw 'Appointment did not complete.' }
    Wait-State { (Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND appointment_status='COMPLETED' AND bill_delivered_at IS NULL AND bill_retry_at IS NOT NULL;") -eq '1' } 55
    if ((Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '0') { throw 'Unexpected bill during outage.' }
    Evidence "PASS: appointment $id completed with Kafka unavailable. Durable outbox retry recorded and bill absent."

    $stage = 'Kafka restart and event inspection'
    Start-Broker
    Wait-State { (Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND bill_delivered_at IS NOT NULL AND bill_retry_at IS NULL;") -eq '1' } 110
    if ((Get-TopicEnd) -ne ($before+1)) { throw 'Unexpected number of Kafka publications.' }
    $lines = @(& $java -cp $cp org.apache.kafka.tools.consumer.ConsoleConsumer --bootstrap-server $endpoint --topic $topic --partition 0 --offset $before --max-messages 1 --timeout-ms 12000 --formatter-property print.key=true)
    $event = $lines | Where-Object { $_.StartsWith("$id`t") }
    if ($LASTEXITCODE -or !$event) { throw 'Published event could not be read.' }
    $payload = ($event -split "`t",2)[1] | ConvertFrom-Json
    if ($payload.patientId -cne $patientId -or $payload.doctorId -cne $doctorId -or
        [decimal]$payload.consultationFee -ne 800 -or $payload.currency -cne 'INR') { throw 'Kafka event snapshot mismatch.' }
    if ((Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '0') { throw 'Unexpected bill while Billing was stopped.' }
    Evidence "PASS: broker accepted exact appointment snapshot at offset $before while Billing was down."

    $stage = 'Billing restart and bill issuance'
    $null = Start-App 'billing-service' 8084 $billing
    $billSql = "SELECT bill_id, appointment_id, patient_id, doctor_id, consultation_fee, total_amount, payment_status, created_at FROM bills WHERE appointment_id='$id';"
    Wait-State { [bool](Read-Sql $billing $billSql) } 65
    $original = Read-Sql $billing $billSql
    $columns = $original -split "`t"
    if ($columns.Count -ne 8 -or $columns[0] -cne $id -or $columns[1] -cne $id -or $columns[2] -cne $patientId -or
        $columns[3] -cne $doctorId -or $columns[4] -ne '800.00' -or $columns[5] -ne '800.00' -or
        $columns[6] -cne 'PENDING') { throw 'Bill snapshot mismatch.' }
    $owner = Get-Login 'sanjay@example.test' $sanjaySecret
    $bill = Invoke-Api GET "$gateway/bills/$id" 200 $owner
    if ($bill.currency -cne 'INR' -or [decimal]$bill.amount -ne 800) { throw 'Bill API amount or currency mismatch.' }
    Wait-State { Confirm-Group ($before+1) } 30
    Evidence "PASS: Billing recovered, committed the event, and generated pending bill $id for INR 800.00."

    $stage = 'exact Kafka replay and final uniqueness'
    $event | & $java -cp $cp org.apache.kafka.tools.ConsoleProducer --bootstrap-server $endpoint --topic $topic --reader-property parse.key=true --command-property acks=all
    if ($LASTEXITCODE) { throw 'Kafka replay failed.' }
    if ((Get-TopicEnd) -ne ($before+2)) { throw 'Replay did not append exactly one record.' }
    Wait-State { Confirm-Group ($before+2) } 35
    if ((Read-Sql $billing "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '1' -or
        (Read-Sql $billing $billSql) -cne $original) { throw 'Replay changed the bill or its uniqueness.' }
    Evidence "PASS: exact event replay consumed. Exactly one unchanged bill for appointment $id. Phase 8.2 essential checks passed."
} catch {
    Evidence "FAIL [$stage] $($_.Exception.Message)"
    throw
} finally {
    foreach ($service in $services) { Stop-OwnedProcess $service; $service.Dispose() }
    foreach ($log in $logs) { try { $log.Copy.GetAwaiter().GetResult() } finally { $log.Stream.Dispose() } }
    if ($brokerStopped) {
        try { Start-Broker; Evidence 'INFO: Kafka restored during cleanup.' }
        catch { Evidence "FAIL [Kafka cleanup] $($_.Exception.Message)" }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
    $http.Dispose()
}
