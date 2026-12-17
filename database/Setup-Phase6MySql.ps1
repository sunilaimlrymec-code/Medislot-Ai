[CmdletBinding()]
param(
    [string] $MySqlHome = 'C:\Program Files\MySQL\MySQL Server 8.0',
    [switch] $CheckMain,
    [switch] $AuditIsolatedAccounts,
    [switch] $ResetIsolatedPatientPassword
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$uuidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
$channel = 'MediSlotPhase6Setup'
$client = Join-Path $MySqlHome 'bin\mysql.exe'
$server = Join-Path $MySqlHome 'bin\mysqld.exe'
$admin = Join-Path $MySqlHome 'bin\mysqladmin.exe'
$memory = "--protocol=MEMORY --shared-memory-base-name=$channel --user=root"
$tcp = '--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED'
$patient = @{ Source = 'patient_db'; SourceUser = 'medislot_patient'; Schema = 'medislot_phase6_patient'; User = 'medislot_p6_patient'; Module = 'patient-service'; History = '1:1'; Version = 1 }
$doctor = @{ Source = 'doctor_db'; SourceUser = 'medislot_doctor'; Schema = 'medislot_phase6_doctor'; User = 'medislot_p6_doctor'; Module = 'doctor-service'; History = '1:1,2:1'; Version = 2 }
$appointment = @{ Source = 'appointment_db'; SourceUser = 'medislot_appointment'; Schema = 'medislot_phase6_appointment'; User = 'medislot_p6_appointment'; Module = 'appointment-service'; History = '1:1,2:1'; Version = 2 }
$migration = @{ Schema = $appointment.Schema; User = 'medislot_p6_migration'; History = $appointment.History }
$owners = @($patient, $doctor, $appointment)
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$live = $null
$success = $false
$stage = 'local prerequisites'

function Read-Secret([string] $prompt) {
    $value = Read-Host $prompt -AsSecureString
    $secrets.Add($value)
    if (!$value.Length) { throw 'A required masked password was empty.' }
    return $value
}

function Sql([string] $connection, [Security.SecureString] $secret, [string] $statement) {
    Invoke-MySqlQuery $client $connection $secret $statement
}

function Main-Read($owner, [string] $query) {
    $connection = "--protocol=TCP --host=127.0.0.1 --port=3306 --ssl-mode=REQUIRED --user=$($owner.SourceUser) --database=$($owner.Source)"
    Sql $connection $owner.SourceSecret "START TRANSACTION READ ONLY; $query COMMIT;"
}

function Get-FixtureInsert($owner, [string] $table, [string] $filter, [int] $expected) {
    $columns = @((Main-Read $owner "SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='$table' AND extra NOT LIKE '%VIRTUAL GENERATED%' AND extra NOT LIKE '%STORED GENERATED%' ORDER BY ordinal_position;") -split '\r?\n')
    if (@($columns | Where-Object { $_ -notmatch '^[a-z_][a-z0-9_]*$' }).Count) {
        throw 'Fixture validation failed. Unexpected source table columns.'
    }
    # Encode text, numeric and date values without embedding raw fixture values in SQL.
    $values = foreach ($column in $columns) {
        "IF($column IS NULL, 'NULL', CONCAT('CONVERT(UNHEX(',CHAR(39),HEX(CAST($column AS CHAR CHARACTER SET utf8mb4)),CHAR(39),') USING utf8mb4)'))"
    }
    $quotedColumns = ($columns | ForEach-Object { '`' + $_ + '`' }) -join ','
    $prefix = 'INSERT INTO `' + $table + '` (' + $quotedColumns + ') VALUES ('
    $rows = @((Main-Read $owner "SELECT CONCAT('$prefix', CONCAT_WS(',', $($values -join ',')), ');') FROM $table WHERE $filter;") -split '\r?\n')
    if ($rows.Count -ne $expected -or @($rows | Where-Object { !$_.StartsWith($prefix) }).Count) {
        throw 'Fixture validation failed. Unexpected row count or export format.'
    }
    return $rows -join "`n"
}

function Start-Isolated([switch] $Bootstrap) {
    $network = if ($Bootstrap) { '--skip-networking' }
               else { '--bind-address=127.0.0.1 --port=3307 --require-secure-transport=ON' }
    $arguments = "--no-defaults --basedir=`"$MySqlHome`" --datadir=`"$data`" --mysqlx=OFF --skip-log-bin --skip-name-resolve --partial-revokes=ON --shared-memory --shared-memory-base-name=$channel --caching-sha2-password-auto-generate-rsa-keys=OFF --sha256-password-auto-generate-rsa-keys=OFF $network"
    Start-Process -FilePath $server -ArgumentList $arguments -WindowStyle Hidden -PassThru
}

function Wait-ForSql($process, [string] $connection, [Security.SecureString] $secret, [string] $query) {
    $deadline = [DateTime]::UtcNow.AddSeconds(40)
    do {
        if ($process.HasExited) { throw 'Isolated MySQL exited during startup.' }
        try { return Sql $connection $secret $query } catch { Start-Sleep -Milliseconds 750 }
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Isolated MySQL did not become ready.'
}

$historySql = "SELECT GROUP_CONCAT(CONCAT(COALESCE(version,'none'),':',success) ORDER BY installed_rank) FROM flyway_schema_history;"
try {
    if ($AuditIsolatedAccounts -or $ResetIsolatedPatientPassword) {
        if ($CheckMain -or ($AuditIsolatedAccounts -and $ResetIsolatedPatientPassword)) {
            throw 'Choose one maintenance mode.'
        }
        $stage = 'isolated administrative connection identity'
        $expectedUuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
        if ($ResetIsolatedPatientPassword) {
            $stage = 'guarded isolated patient password correction'
            $null = Reset-Phase6PatientPassword $client $expectedUuid $mainUuid $patient
            return
        }
        $rootSecret = Read-Secret 'Existing isolated MySQL root password'
        Assert-IsolatedRoot $client $memory $rootSecret $expectedUuid $mainUuid $data
        Write-Host "PASS: isolated root session verified on port 3307, UUID $expectedUuid."

        $stage = 'isolated account metadata and grants'
        $auditAccounts = @($patient, $doctor, $appointment, $migration)
        foreach ($owner in $auditAccounts) {
            $details = Sql $memory $rootSecret @"
START TRANSACTION READ ONLY;
SELECT Host, plugin, ssl_type, account_locked, password_expired
FROM mysql.user WHERE User='$($owner.User)' ORDER BY Host;
COMMIT;
"@
            if (!$details) {
                Write-Host "FAIL: $($owner.User) has no account row."
                continue
            }
            foreach ($entry in ($details -split '\r?\n')) {
                $hostName, $plugin, $sslType, $locked, $expired = $entry -split "`t"
                Write-Host "$($owner.User)@$hostName plugin=$plugin TLS=$sslType locked=$locked expired=$expired"
                if ($hostName -ceq '127.0.0.1') {
                    $principal = "'$($owner.User)'@'127.0.0.1'"
                    # MySQL 8 SHOW GRANTS returns privileges and roles without authentication strings.
                    $grants = Sql $memory $rootSecret "START TRANSACTION READ ONLY; SHOW GRANTS FOR $principal; COMMIT;"
                    Write-Host $grants
                }
            }
        }

        $stage = 'isolated TLS account checks'
        $allPassed = $true
        foreach ($owner in $auditAccounts) {
            $secret = Read-Secret "Existing isolated password for $($owner.User)"
            try {
                $connection = "$tcp --user=$($owner.User) --database=$($owner.Schema)"
                $actual = Sql $connection $secret "START TRANSACTION READ ONLY; SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER(); COMMIT;"
                if ($actual -cne "$expectedUuid`t3307`t$($owner.Schema)`t$($owner.User)@127.0.0.1") {
                    throw 'Server identity mismatch for the isolated account.'
                }
                Write-Host "PASS: $($owner.User) logged in over TLS to $($owner.Schema)."
            } catch {
                if ($_.Exception.Message -notmatch '^(MySQL |Server identity )') { throw }
                Write-Host "FAIL: $($owner.User). $($_.Exception.Message)"
                $allPassed = $false
            }
        }
        if (!$allPassed) { throw 'Unverified isolated account credentials. No account was changed.' }
        return
    }
    foreach ($exe in @($client, $server, $admin)) {
        if (!(Test-Path -LiteralPath $exe -PathType Leaf)) { throw 'MySQL Server 8.0 tools are required.' }
    }
    if (!$CheckMain -and ((Test-Path -LiteralPath $data) -or (Get-NetTCPConnection -State Listen -LocalPort 3307 -ErrorAction SilentlyContinue))) {
        throw 'The isolated data directory must be new and port 3307 must be free.'
    }
    Write-Host "Source: 127.0.0.1:3306 ($mainUuid), read only."
    Write-Host "Target: 127.0.0.1:3307, new data directory $data."
    foreach ($owner in $owners) {
        $stage = "main read-only connection for $($owner.SourceUser)"
        $owner.SourceSecret = Read-Secret "Existing main MySQL password for $($owner.SourceUser)"
        $identity = Main-Read $owner "SELECT @@server_uuid, @@port, DATABASE(), SUBSTRING_INDEX(CURRENT_USER(), '@', 1);"
        if ($identity -cne "$mainUuid`t3306`t$($owner.Source)`t$($owner.SourceUser)") {
            throw 'Server identity mismatch. Expected the configured UUID, port, schema, and account.'
        }
        if ((Main-Read $owner $historySql) -cne $owner.History) {
            throw 'Fixture validation failed. Unexpected source migration history.'
        }
        Write-Host "PASS: $($owner.SourceUser) reached $($owner.Source) in read-only mode. Flyway history $($owner.History)."
    }
    if ($CheckMain) { return }
    $stage = 'main read-only fixture checks'
    $patientId = Main-Read $patient @'
SELECT u.user_id FROM users u JOIN patients p ON p.user_id = u.user_id
WHERE BINARY u.email = 'sanjay@example.test' AND BINARY p.full_name = 'Sanjay' AND u.active = 1 AND u.role = 'PATIENT';
'@
    $doctorRow = Main-Read $doctor @'
SELECT doctor_id,user_id,schedule_revision FROM doctors
WHERE BINARY full_name = 'Dr. Shreyas Kulkarni' AND BINARY specialization = 'Cardiology'
  AND consultation_fee = 800.00 AND active = 1;
'@
    $doctorId, $doctorUser, $revision = $doctorRow -split "`t"
    if (@($doctorRow -split "`n").Count -ne 1 -or $patientId -cnotmatch $uuidPattern -or
        $doctorId -cnotmatch $uuidPattern -or $doctorUser -cnotmatch $uuidPattern -or $revision -notmatch '^[1-9][0-9]*$') {
        throw 'Expected exact approved patient and doctor fixtures.'
    }
    if ((Main-Read $patient "SELECT COUNT(*) FROM users WHERE user_id='$doctorUser' AND active=1 AND role='DOCTOR';") -ne '1') {
        throw 'Fixture validation failed. The linked doctor login is missing or inactive.'
    }
    $slotRows = @( (Main-Read $appointment @"
SELECT CONCAT(s.slot_id, ':', s.source_schedule_id) FROM appointment_db.appointment_slots s
WHERE s.doctor_id = '$doctorId' AND s.slot_status = 'AVAILABLE' AND s.schedule_retired = 0 AND s.start_at > UTC_TIMESTAMP(6)
  AND ((s.start_at = '2026-12-27 04:30:00' AND s.end_at = '2026-12-27 05:00:00')
    OR (s.start_at = '2026-12-27 05:00:00' AND s.end_at = '2026-12-27 05:30:00'))
  AND NOT EXISTS (SELECT 1 FROM appointment_db.appointments a WHERE a.reserved_slot_id = s.slot_id)
ORDER BY s.start_at;
"@) -split '\r?\n' )
    if ($slotRows.Count -ne 2) { throw 'Expected two future and unreserved approved slots.' }
    $slotA, $scheduleId = $slotRows[0] -split ':'
    $slotB, $secondSchedule = $slotRows[1] -split ':'
    if ($slotA -cnotmatch $uuidPattern -or $slotB -cnotmatch $uuidPattern -or $scheduleId -cnotmatch $uuidPattern -or
        $secondSchedule -cne $scheduleId) { throw 'Slots must share one approved schedule.' }
    if ((Main-Read $doctor "SELECT COUNT(*) FROM doctor_schedules WHERE schedule_id='$scheduleId' AND doctor_id='$doctorId' AND active=1 AND time_zone='Asia/Kolkata';") -ne '1' -or
        (Main-Read $doctor "SELECT COUNT(*) FROM pending_schedule_changes WHERE doctor_id='$doctorId' AND command_id IS NOT NULL;") -ne '0' -or
        (Main-Read $appointment "SELECT COUNT(*) FROM doctor_slot_publications WHERE doctor_id='$doctorId' AND revision=$revision AND accepted=1;") -ne '1') {
        throw 'Schedule publication state is inconsistent.'
    }

    $stage = 'main read-only fixture extraction'
    foreach ($owner in $owners) {
        $historyDefinition = (Main-Read $owner 'SHOW CREATE TABLE flyway_schema_history;') -split "`t", 2
        if ($historyDefinition.Count -ne 2 -or $historyDefinition[0] -cne 'flyway_schema_history' -or
            !$historyDefinition[1].StartsWith('CREATE TABLE ')) { throw 'Fixture validation failed. Unexpected Flyway table definition.' }
        $owner.HistoryDdl = $historyDefinition[1] + ';'
        $owner.HistoryRows = Get-FixtureInsert $owner 'flyway_schema_history' 'success=1' $owner.Version
    }
    $fixtureRows = @(
        @{ Owner = $patient; Sql = Get-FixtureInsert $patient 'users' "user_id IN ('$patientId','$doctorUser')" 2 }
        @{ Owner = $patient; Sql = Get-FixtureInsert $patient 'patients' "user_id='$patientId'" 1 }
        @{ Owner = $doctor; Sql = Get-FixtureInsert $doctor 'doctors' "doctor_id='$doctorId' AND schedule_revision=$revision" 1 }
        @{ Owner = $doctor; Sql = Get-FixtureInsert $doctor 'doctor_schedules' "doctor_id='$doctorId' AND schedule_id='$scheduleId'" 1 }
        @{ Owner = $appointment; Sql = Get-FixtureInsert $appointment 'appointment_slots' "slot_id IN ('$slotA','$slotB') AND slot_status='AVAILABLE' AND schedule_retired=0" 2 }
        @{ Owner = $appointment; Sql = Get-FixtureInsert $appointment 'doctor_slot_publications' "doctor_id='$doctorId' AND revision=$revision AND accepted=1" 1 }
    )

    $stage = 'explicit setup authorization'
    if ((Read-Host 'After approving initialization, generated MySQL material and fixture copying, type SETUP PHASE6 ISOLATED') -cne 'SETUP PHASE6 ISOLATED') { return }
    $rootSecret = Read-Secret 'Choose isolated MySQL root password'
    foreach ($owner in @($patient, $doctor, $appointment, $migration)) {
        $owner.Secret = Read-Secret "Choose password for $($owner.User)"
        $null = Password-Literal $owner.Secret
    }
    $null = Password-Literal $rootSecret
    $stage = 'isolated initialization and UUID check'
    $null = New-Item -ItemType Directory -Path $data
    $initializer = Start-Process -FilePath $server -ArgumentList "--no-defaults --initialize-insecure --basedir=`"$MySqlHome`" --datadir=`"$data`" --caching-sha2-password-auto-generate-rsa-keys=OFF --sha256-password-auto-generate-rsa-keys=OFF" -WindowStyle Hidden -Wait -PassThru
    try { if ($initializer.ExitCode -ne 0) { throw 'Initialization failed.' } } finally { $initializer.Dispose() }
    $live = Start-Isolated -Bootstrap
    $identity = Wait-ForSql $live $memory $null 'SELECT @@server_uuid, @@datadir, @@skip_networking, @@shared_memory_base_name;'
    $isolatedUuid, $actualData, $noTcp, $actualChannel = $identity -split "`t"
    if ($isolatedUuid -cnotmatch $uuidPattern -or $isolatedUuid -ceq $mainUuid -or
        $actualData.Replace('/', '\').TrimEnd('\') -ne $data.TrimEnd('\') -or $noTcp -ne '1' -or $actualChannel -cne $channel) {
        throw 'Unexpected bootstrap instance.'
    }

    $stage = 'isolated schema and fixture import'
    foreach ($owner in $owners) {
        $null = Sql $memory $null "CREATE DATABASE $($owner.Schema) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
        $folder = Join-Path $root "$($owner.Module)/src/main/resources/db/migration"
        for ($version = 1; $version -le $owner.Version; $version++) {
            $file = @(Get-ChildItem -LiteralPath $folder -Filter "V${version}__*.sql")
            if ($file.Count -ne 1) { throw 'Expected a single local migration source.' }
            $null = Sql "$memory --database=$($owner.Schema)" $null (Get-Content -LiteralPath $file[0].FullName -Raw -Encoding UTF8)
        }
        $null = Sql "$memory --database=$($owner.Schema)" $null ($owner.HistoryDdl + "`n" + $owner.HistoryRows)
    }
    foreach ($fixture in $fixtureRows) {
        $null = Sql "$memory --database=$($fixture.Owner.Schema)" $null $fixture.Sql
    }

    $stage = 'isolated account provisioning'
    foreach ($owner in @($patient, $doctor, $appointment, $migration)) {
        $principal = "'$($owner.User)'@'127.0.0.1'"
        $privileges = if ($owner.User -eq $migration.User) { 'SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES' }
                      else { 'SELECT, INSERT, UPDATE, DELETE' }
        $null = Sql $memory $null "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'; CREATE USER $principal IDENTIFIED BY $(Password-Literal $owner.Secret) REQUIRE SSL; GRANT $privileges ON $($owner.Schema).* TO $principal;"
    }
    $null = Sql $memory $null "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'; ALTER USER 'root'@'localhost' IDENTIFIED BY $(Password-Literal $rootSecret);"
    $null = Invoke-MySqlTool $admin "--no-defaults $memory shutdown" $rootSecret
    if (!$live.WaitForExit(15000)) { throw 'Bootstrap shutdown did not complete.' }
    $live.Dispose()
    $live = $null

    $stage = 'final isolated TLS, history, and fixture checks'
    $live = Start-Isolated
    $actual = Wait-ForSql $live "$tcp --user=$($patient.User) --database=$($patient.Schema)" $patient.Secret 'SELECT @@server_uuid, @@port;'
    if ($actual -cne "$isolatedUuid`t3307") { throw 'Unexpected isolated TCP connection.' }
    foreach ($owner in @($patient, $doctor, $appointment, $migration)) {
        $connection = "$tcp --user=$($owner.User) --database=$($owner.Schema)"
        if ((Sql $connection $owner.Secret 'SELECT @@server_uuid, @@port, DATABASE();') -cne "$isolatedUuid`t3307`t$($owner.Schema)" -or
            (Sql $connection $owner.Secret $historySql) -cne $owner.History) { throw 'Unverified isolated account or history.' }
    }
    $p = "$tcp --user=$($patient.User) --database=$($patient.Schema)"
    $d = "$tcp --user=$($doctor.User) --database=$($doctor.Schema)"
    $a = "$tcp --user=$($appointment.User) --database=$($appointment.Schema)"
    if ((Sql $p $patient.Secret 'SELECT (SELECT COUNT(*) FROM users), (SELECT COUNT(*) FROM patients);') -cne "2`t1" -or
        (Sql $d $doctor.Secret 'SELECT (SELECT COUNT(*) FROM doctors), (SELECT COUNT(*) FROM doctor_schedules), (SELECT COUNT(*) FROM pending_schedule_changes);') -cne "1`t1`t0" -or
        (Sql $a $appointment.Secret "SELECT (SELECT COUNT(*) FROM appointment_slots WHERE slot_status='AVAILABLE' AND schedule_retired=0 AND start_at>UTC_TIMESTAMP(6)), (SELECT COUNT(*) FROM appointments), (SELECT COUNT(*) FROM doctor_slot_publications), (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='appointment_receipts');") -cne "2`t0`t1`t0") {
        throw 'Unexpected copied fixture counts or V3 table.'
    }
    $success = $true
    Write-Host "PASS: isolated MySQL UUID $isolatedUuid on TCP 3307, PID $($live.Id)."
    Write-Host 'Patient V1, Doctor V2 and Appointment V2 are ready. The instance remains running for separately approved verification.'
} catch {
    $reason = $_.Exception.Message
    if ($reason -notmatch '^(MySQL |Fixture |Server identity |Expected |Slots must|Schedule publication|Unexpected |Unverified |Initialization failed|Isolated MySQL|Bootstrap shutdown|Password confirmation|Passwords cannot|A required masked|The isolated data directory|Choose one maintenance mode)') {
        $reason = 'Unexpected local error. Raw details are suppressed.'
    }
    Write-Host "FAIL during ${stage}. $reason"
    if (Test-Path -LiteralPath $data) { Write-Host 'The isolated data directory is retained for review.' }
} finally {
    if ($live) {
        try { if (!$success) { Stop-OwnedProcess $live } } finally { $live.Dispose() }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
}
if (!$success) { exit 1 }
