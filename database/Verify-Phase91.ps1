[CmdletBinding()]
param(
    [Parameter(Mandatory)][Guid] $BookingSlot,
    [Parameter(Mandatory)][Guid] $DestinationSlot
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
Add-Type -AssemblyName System.Net.Http

$log = Join-Path $PSScriptRoot 'phase-9.1-verification.log'
$writeMarker = Join-Path $PSScriptRoot 'phase-9.1-writes.started.log'
$uuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$data = Join-Path $env:LOCALAPPDATA 'MediSlot-Phase6\data'
$memory = '--protocol=MEMORY --shared-memory-base-name=MediSlotPhase6Setup --user=root'
$tcp = '--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED'
$mysql = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
$java = Resolve-Executable 'java.exe' 'C:\Program Files\Java\jdk-25.0.2\bin\java.exe'
$patient = @{ Schema='medislot_phase6_patient'; User='medislot_p6_patient'; Prefix='PATIENT' }
$doctor = @{ Schema='medislot_phase6_doctor'; User='medislot_p6_doctor'; Prefix='DOCTOR' }
$appointment = @{ Schema='medislot_phase6_appointment'; User='medislot_p6_appointment'; Prefix='APPOINTMENT' }
$migrator = @{ Schema=$appointment.Schema; User='medislot_p6_migration' }
$patientId = 'a4e13022-1dd5-49e3-b766-c97cf2919ac2'
$doctorId = '1835e06e-128b-4b63-b542-792666fc8115'
$ownerEmail = 'sanjay@example.test'
$otherEmail = 'vardhan@gmail.com'
$sourceSlot = $BookingSlot.ToString()
$targetSlot = $DestinationSlot.ToString()
$ids = "'$sourceSlot','$targetSlot'"
$guidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$gateway = 'http://127.0.0.1:8080/api/v1'
$mcp = 'http://127.0.0.1:8085/mcp'
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$streams = [Collections.Generic.List[hashtable]]::new()
$handler = [Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$handler.UseProxy = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.Timeout = [TimeSpan]::FromSeconds(15)
$stage = 'preflight'

function Evidence([string] $message) {
    $line = "$(Get-Date -Format o) $message"
    Add-Content -LiteralPath $log -Value $line
    Write-Host $line
}

function Assert-Result([bool] $condition, [string] $message) {
    if (!$condition) { throw $message }
}

function Read-Secret([string] $prompt) {
    do {
        $secret = Read-Host $prompt -AsSecureString
        $secrets.Add($secret)
        if (!$secret.Length) { Write-Host 'Enter an existing credential at the masked prompt.' }
    } until ($secret.Length)
    return $secret
}

function Read-Sql($account, [string] $statement) {
    $connection = "$tcp --user=$($account.User) --database=$($account.Schema)"
    Invoke-MySqlQuery $mysql $connection $account.Secret "START TRANSACTION READ ONLY; $statement COMMIT;"
}

function Connect-IsolatedRoot {
    while ($true) {
        $secret = Read-Secret 'Existing isolated MySQL root password'
        try {
            Assert-IsolatedRoot $mysql $memory $secret $uuid $mainUuid $data
            return $secret
        } catch {
            if ($_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
            Evidence 'FAIL: isolated root authentication rejected. Re-enter the existing root password.'
        }
    }
}

function Confirm-Account($account) {
    $expected = @($uuid,'3307',$account.Schema,"$($account.User)@127.0.0.1") -join [char]9
    Assert-Result ((Read-Sql $account 'SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER();') -ceq $expected) "Unexpected isolated identity for $($account.User)."
    $scoped = ' ON `?' + [regex]::Escape($account.Schema) + '`?\.\* TO '
    $grants = @( (Read-Sql $account 'SHOW GRANTS;') -split '\r?\n' | Where-Object { $_ -notmatch '^GRANT USAGE ON \*\.\* TO ' -or $_ -match 'WITH GRANT OPTION' } )
    Assert-Result ($grants.Count -gt 0) "Missing schema grant for $($account.User)."
    foreach ($grant in $grants) {
        Assert-Result ($grant -notmatch 'WITH GRANT OPTION' -and ($grant -replace '\\_', '_') -match $scoped) "Unexpected grant for $($account.User)."
    }
}

function Connect-ScopedAccount($account) {
    while ($true) {
        foreach ($prompt in @('Existing','Re-enter existing')) {
            $account.Secret = Read-Secret "$prompt isolated MySQL password for $($account.User)"
            try {
                Confirm-Account $account
                Evidence "PASS: authenticated and verified scoped grants for $($account.User) on 3307."
                return
            } catch {
                if ($_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
                Evidence "FAIL: existing credential rejected for $($account.User)."
            }
        }
        Evidence "INFO: offering recovery for $($account.User) only. The guarded helper requires explicit local approval."
        try { $recovered = Reset-IsolatedRuntimePassword $mysql $uuid $mainUuid $account $rootSecret }
        catch {
            if ($_.Exception.Message -cne 'Password confirmation does not match. No change was made.') { throw }
            Evidence "FAIL: password confirmation did not match for $($account.User)."
            continue
        }
        if ($recovered) {
            $account.Secret = $recovered
            Confirm-Account $account
            Evidence "PASS: recovered and verified $($account.User) on 3307."
            return
        }
        Evidence "INFO: reset declined for $($account.User). Re-enter its existing password."
    }
}

function Wait-Healthy([Diagnostics.Process] $process, [string] $module, [int] $port) {
    $deadline = [DateTime]::UtcNow.AddSeconds(75)
    do {
        if ($process.HasExited) { throw "$module exited during startup. See its process logs." }
        try {
            if ((Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2).status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Milliseconds 750
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$module did not reach UP. See its process logs."
}

function Start-App([string] $module, [int] $port, $account = $null, [switch] $ApplyV5) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    $flyway = if ($ApplyV5) {
        '--spring.flyway.enabled=true --spring.flyway.target=5 --spring.flyway.baseline-on-migrate=false --spring.flyway.clean-disabled=true'
    } else { '--spring.flyway.enabled=false' }
    $argsText = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port={1} {2}' -f $jar,$port,$flyway
    $info = New-ExecutableStartInfo $java $argsText
    $child = $info.EnvironmentVariables
    $child['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    $child['PATIENT_SERVICE_URL'] = 'http://127.0.0.1:8081'
    $child['DOCTOR_SERVICE_URL'] = 'http://127.0.0.1:8082'
    $child['APPOINTMENT_SERVICE_URL'] = 'http://127.0.0.1:8083'
    $child['APPOINTMENT_BILLING_DELIVERY_ENABLED'] = 'false'
    foreach ($name in 'DOCTOR_IDENTITY_TOKEN','DOCTOR_PUBLICATION_TOKEN','APPOINTMENT_BILLING_TOKEN','MCP_APPOINTMENT_PROPOSAL_TOKEN') {
        $child.Remove($name)
    }
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    if ($module -in @('appointment-service','mcp-server')) { Set-ChildPassword $info 'MCP_APPOINTMENT_PROPOSAL_TOKEN' $proposalToken }
    if ($account) {
        $prefix = $account.Prefix
        $child["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3307/$($account.Schema)?sslMode=REQUIRED"
        $child["${prefix}_DB_USERNAME"] = $account.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $account.Secret
    }
    if ($ApplyV5) {
        $child['SPRING_FLYWAY_URL'] = $child['APPOINTMENT_DB_URL']
        $child['SPRING_FLYWAY_USER'] = $migrator.User
        Set-ChildPassword $info 'SPRING_FLYWAY_PASSWORD' $migrator.Secret
    }
    $process = [Diagnostics.Process]::Start($info)
    $processes.Add($process)
    foreach ($stream in @(@($process.StandardOutput.BaseStream,'stdout'), @($process.StandardError.BaseStream,'stderr'))) {
        $file = [IO.File]::Open((Join-Path $PSScriptRoot "phase-9.1-$module-$($process.Id).$($stream[1]).log"), 'Create', 'Write', 'Read')
        $streams.Add(@{ File=$file; Copy=$stream[0].CopyToAsync($file) })
    }
    Wait-Healthy $process $module $port
}

function Send-Request([string] $method, [string] $url, [int] $expected, [string] $bearer = '',
        $body = $null, [switch] $McpRequest) {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), $url)
    try {
        if ($bearer) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $bearer) }
        if ($McpRequest) { $request.Headers.Add('Accept', 'application/json, text/event-stream') }
        if ($null -ne $body) {
            $request.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Depth 8 -Compress), [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $http.SendAsync($request).GetAwaiter().GetResult()
        try {
            $status = [int]$response.StatusCode
            Assert-Result ($status -eq $expected) "$method $(([Uri]$url).AbsolutePath) returned HTTP $status, expected $expected."
            if ($response.IsSuccessStatusCode -and $status -ne 204) {
                try { return $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json }
                catch { throw "$method $(([Uri]$url).AbsolutePath) returned an invalid JSON response." }
            }
        } finally { $response.Dispose() }
    } finally { $request.Dispose() }
}

function Get-Login([string] $label, [string] $email) {
    while ($true) {
        $secret = Read-Secret "Existing $label login password"
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
        try {
            $result = Send-Request POST "$gateway/auth/login" 200 -body @{
                email=$email; password=[Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
            }
            Assert-Result ($result.tokenType -ceq 'Bearer' -and [bool]$result.accessToken) 'No access token returned.'
            return $result.accessToken
        } catch {
            if ($_.Exception.Message -cne 'POST /api/v1/auth/login returned HTTP 401, expected 200.') { throw }
            Evidence "FAIL: $label login rejected. Re-enter the existing password."
        } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
    }
}

function Invoke-Mcp([string] $method, [string] $bearer, [hashtable] $params, [int] $status = 200) {
    Send-Request POST $mcp $status $bearer @{ jsonrpc='2.0'; id=1; method=$method; params=$params } -McpRequest
}

function Call-Tool([string] $name, [hashtable] $arguments) {
    $reply = Invoke-Mcp 'tools/call' $owner @{ name=$name; arguments=$arguments }
    if (!$reply.PSObject.Properties['result']) { throw "Tool $name returned an MCP protocol error." }
    if ($reply.result.PSObject.Properties['isError'] -and $reply.result.isError) {
        $code = 'MCP_ERROR'
        if ($reply.result.PSObject.Properties['structuredContent'] -and $reply.result.structuredContent.PSObject.Properties['code']) {
            $code = $reply.result.structuredContent.code
        }
        if ($code -notmatch '^[A-Z_]{1,40}$') { $code = 'MCP_ERROR' }
        throw "Tool $name failed ($code)."
    }
    return $reply.result.structuredContent
}

function Assert-Proposal($proposal, [string] $operation) {
    Assert-Result ($proposal.status -ceq 'CONFIRMATION_REQUIRED' -and $proposal.operation -ceq $operation -and
        $proposal.proposalId -match $guidPattern -and [DateTimeOffset]$proposal.expiresAt -gt [DateTimeOffset]::UtcNow) "Unexpected $operation proposal response."
    Evidence "PASS: $operation tool returned proposal $($proposal.proposalId) requiring confirmation."
}

function Assert-Slot([string] $slotId, [bool] $reserved, [string] $appointmentId = '') {
    $status = if ($reserved) { 'BOOKED' } else { 'AVAILABLE' }
    $count = if ($reserved) { '1' } else { '0' }
    $idFilter = if ($reserved) { " AND a.appointment_id='$appointmentId'" } else { '' }
    $row = Read-Sql $appointment @"
SELECT s.slot_status, (SELECT COUNT(*) FROM appointments a WHERE a.reserved_slot_id=s.slot_id$idFilter)
FROM appointment_slots s WHERE s.slot_id='$slotId' AND s.schedule_retired=0;
"@
    Assert-Result ($row -ceq "$status`t$count") "Unexpected reservation state for $slotId."
}


try {
    Evidence "START: Phase 9.1. Approved booking slot $sourceSlot and destination $targetSlot."
    Assert-Result ($sourceSlot -cne $targetSlot) 'Use two distinct existing slots.'
    Assert-Result (!(Test-Path -LiteralPath $writeMarker)) 'A prior run reached the write gate. Inspect the saved IDs before resuming.'
    Assert-Result (!(netstat -ano -p tcp | Select-String ':(808[0-5])\s+\S+\s+LISTENING')) 'Ports 8080–8085 must be free.'
    foreach ($module in 'patient-service','doctor-service','appointment-service','api-gateway','mcp-server') {
        Assert-Result (Test-Path -LiteralPath (Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar")) "$module packaged JAR is missing."
    }
    $stage = 'isolated identity and scoped credentials'
    $rootSecret = Connect-IsolatedRoot
    Evidence "PASS: isolated root verified on 3307, UUID $uuid."
    foreach ($account in @($patient,$doctor,$appointment,$migrator)) { Connect-ScopedAccount $account }

    $stage = 'schema and fixture preflight'
    $historySql = "SELECT GROUP_CONCAT(CONCAT(version,':',success) ORDER BY installed_rank) FROM flyway_schema_history;"
    $oldHistorySql = "SELECT version, success, checksum FROM flyway_schema_history WHERE version IN ('1','2','3','4') ORDER BY installed_rank;"
    $beforeHistory = Read-Sql $appointment $oldHistorySql
    $version = Read-Sql $appointment $historySql
    Assert-Result ($version -in @('1:1,2:1,3:1,4:1','1:1,2:1,3:1,4:1,5:1')) 'Unexpected Appointment migration history.'
    Assert-Result ((Read-Sql $patient $historySql) -ceq '1:1') 'Unexpected Patient migration history.'
    Assert-Result ((Read-Sql $doctor $historySql) -ceq '1:1,2:1') 'Unexpected Doctor migration history.'

    $fixture = Read-Sql $patient "SELECT COUNT(*) FROM users u JOIN patients p ON p.user_id=u.user_id WHERE u.active=1 AND u.role='PATIENT' AND ((BINARY u.email='$ownerEmail' AND p.patient_id='$patientId' AND BINARY p.full_name='Sanjay') OR (BINARY u.email='$otherEmail' AND p.patient_id<>'$patientId' AND BINARY p.full_name='vardhan'));"
    Assert-Result ($fixture -ceq '2') 'The approved patient fixtures could not be verified.'
    Assert-Result ((Read-Sql $doctor "SELECT COUNT(*) FROM doctors WHERE doctor_id='$doctorId' AND BINARY full_name='Dr. Shreyas Kulkarni' AND active=1 AND consultation_fee=800.00;") -ceq '1') 'The approved doctor and fee could not be verified.'

    $slotQuery = @"
SELECT slot_id, DATE_FORMAT(start_at,'%Y-%m-%dT%H:%i:%sZ'), DATE_FORMAT(end_at,'%Y-%m-%dT%H:%i:%sZ')
FROM appointment_slots WHERE slot_id IN ($ids) AND doctor_id='$doctorId' AND schedule_retired=0
AND slot_status='AVAILABLE' AND start_at>UTC_TIMESTAMP(6) + INTERVAL 5 MINUTE ORDER BY start_at;
"@
    $slots = @((Read-Sql $appointment $slotQuery) -split '\r?\n')
    Assert-Result ($slots.Count -eq 2) 'The two approved slots are no longer available and safely in the future.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    $from = ($slots[0] -split "`t")[1]
    $to = ($slots[1] -split "`t")[2]
    $baselineCount = [long](Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($ids);")
    $recordCounts = 'SELECT (SELECT COUNT(*) FROM appointments), (SELECT COUNT(*) FROM appointment_slots), (SELECT COUNT(*) FROM appointment_receipts);'
    $beforeCounts = Read-Sql $appointment $recordCounts
    Evidence "PASS: existing approved fixtures, slot timings (UTC) and migration baseline verified.`n$($slots -join [Environment]::NewLine)"

    $stage = 'application credentials and guarded V5 startup'
    $signingKey = Read-Secret 'Existing isolated JWT signing key'
    do {
        $proposalToken = Read-Secret 'Your locally supplied MCP proposal token'
        if ($proposalToken.Length -lt 32) { Write-Host 'Enter a proposal token of at least 32 characters.' }
    } until ($proposalToken.Length -ge 32)
    Start-App 'patient-service' 8081 $patient
    Start-App 'doctor-service' 8082 $doctor
    Assert-IsolatedRoot $mysql $memory $rootSecret $uuid $mainUuid $data
    Start-App 'appointment-service' 8083 $appointment -ApplyV5:($version -ceq '1:1,2:1,3:1,4:1')
    Assert-Result ((Read-Sql $appointment $historySql) -ceq '1:1,2:1,3:1,4:1,5:1') 'Appointment V5 did not complete successfully.'
    Assert-Result ((Read-Sql $appointment $oldHistorySql) -ceq $beforeHistory) 'An existing Appointment migration record changed.'
    Assert-Result ((Read-Sql $appointment $recordCounts) -ceq $beforeCounts) 'Existing Appointment record counts changed during V5.'
    Evidence 'PASS: guarded V5 verified on isolated MySQL 3307. V1–V4 history/checksums and existing application row counts match the preflight.'
    Start-App 'api-gateway' 8080
    Start-App 'mcp-server' 8085
    $owner = Get-Login 'Sanjay' $ownerEmail
    $other = Get-Login 'vardhan' $otherEmail

    $stage = 'MCP authentication, registration and reads'
    Invoke-Mcp 'tools/list' '' @{} 401
    $tools = Invoke-Mcp 'tools/list' $owner @{}
    $expectedTools = @('book_appointment','cancel_appointment','get_available_slots','get_doctor_details',
        'get_my_appointments','reschedule_appointment','search_doctors')
    Assert-Result ((($tools.result.tools.name | Sort-Object) -join ',') -ceq ($expectedTools -join ',')) 'Unexpected tool registration.'
    Evidence 'PASS: unauthenticated MCP request returned 401 and exactly seven authenticated tools are registered.'
    $details = Call-Tool 'get_doctor_details' @{doctorId=$doctorId}
    Assert-Result ($details.doctorId -ceq $doctorId -and $details.fullName -ceq 'Dr. Shreyas Kulkarni' -and
        [decimal]$details.consultationFee -eq 800 -and $details.currency -ceq 'INR') 'Doctor details did not match the approved fixture.'
    $directory = Call-Tool 'search_doctors' @{specialization=$details.specialization; size=100}
    Assert-Result ($doctorId -in @($directory.items | ForEach-Object doctorId)) 'Doctor discovery did not find the approved doctor.'
    $available = Call-Tool 'get_available_slots' @{doctorId=$doctorId; from=$from; to=$to; size=100}
    $availableIds = @($available.items | ForEach-Object id)
    Assert-Result ($sourceSlot -in $availableIds -and $targetSlot -in $availableIds) 'MCP did not return both approved slots.'
    Evidence 'PASS: search_doctors, get_doctor_details and get_available_slots matched the approved doctor, INR 800.00 fee and both slots.'

    $stage = 'explicit application write gate'
    Assert-Result (((Read-Sql $appointment $slotQuery) -replace "`r","") -ceq ($slots -join "`n")) 'The approved slots changed during preflight.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    Write-Host "Approval scope: Sanjay books slot $sourceSlot, reschedules to $targetSlot, then cancels. Dr. Shreyas Kulkarni, INR 800.00."
    Write-Host "UTC slot windows:`n$($slots -join [Environment]::NewLine)"
    Write-Host 'Authorize three generated proposal UUIDs, one generated appointment UUID and the two server-derived proposal receipt keys. The two existing slots will be released after cancellation.'
    if ((Read-Host 'Type VERIFY PHASE 9.1 WRITES to approve this exact application-write sequence') -cne 'VERIFY PHASE 9.1 WRITES') {
        Evidence 'STOP: application writes were not approved at the local gate.'
        return
    }
    $null = New-Item -ItemType File -Path $writeMarker -Value "Write gate passed $(Get-Date -Format o). See $log for the resulting IDs."
    Evidence 'PASS: explicit write gate accepted for the approved fixtures and ID scope.'

    $stage = 'booking proposal, owner confirmation and one-time use'
    $book = Call-Tool 'book_appointment' @{slotId=$sourceSlot}
    Assert-Proposal $book 'BOOK'
    Assert-Result ($book.destinationSlot.id -ceq $sourceSlot) 'Booking proposal selected a different slot.'
    Assert-Slot $sourceSlot $false
    Assert-Result ([long](Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($ids);") -eq $baselineCount) 'The booking proposal created an appointment before confirmation.'
    Evidence 'PASS: booking proposal left the slot available and created no appointment.'
    $confirm = "$gateway/appointment-proposals"
    Send-Request POST "$confirm/$($book.proposalId)/confirm" 404 $other
    Assert-Slot $sourceSlot $false
    Evidence 'PASS: a different authenticated patient received 404 and the slot stayed available.'
    $booked = Send-Request POST "$confirm/$($book.proposalId)/confirm" 200 $owner
    $id = $booked.id
    Assert-Result ($id -match $guidPattern -and $booked.patientId -ceq $patientId -and $booked.doctorId -ceq $doctorId -and
        $booked.slotId -ceq $sourceSlot -and $booked.status -ceq 'CONFIRMED' -and
        [decimal]$booked.consultationFee -eq 800 -and $booked.currency -ceq 'INR') 'Confirmed booking snapshot mismatch.'
    Assert-Slot $sourceSlot $true $id
    Send-Request POST "$confirm/$($book.proposalId)/confirm" 409 $owner
    Assert-Result ([long](Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($ids);") -eq ($baselineCount + 1)) 'Booking confirmation resulted in an unexpected number of appointments.'
    Evidence "PASS: Gateway confirmed appointment $id. Replayed confirmation returned 409 and created no duplicate."

    $history = Call-Tool 'get_my_appointments' @{}
    $ownRows = @($history.items | Where-Object id -CEQ $id)
    Assert-Result ($ownRows.Count -eq 1 -and $ownRows[0].status -ceq 'CONFIRMED' -and
        $ownRows[0].slotId -ceq $sourceSlot -and !$ownRows[0].PSObject.Properties['patientId']) 'MCP appointment history did not return the expected minimal owner view.'
    Evidence 'PASS: get_my_appointments returned the new patient-owned booking without a patient ID field.'

    $stage = 'rescheduling'
    $move = Call-Tool 'reschedule_appointment' @{appointmentId=$id; slotId=$targetSlot}
    Assert-Proposal $move 'RESCHEDULE'
    Assert-Result ($move.appointmentId -ceq $id -and $move.currentSlot.id -ceq $sourceSlot -and
        $move.destinationSlot.id -ceq $targetSlot) 'Rescheduling proposal snapshot mismatch.'
    Assert-Slot $sourceSlot $true $id
    Assert-Slot $targetSlot $false
    $moved = Send-Request POST "$confirm/$($move.proposalId)/confirm" 200 $owner
    Assert-Result ($moved.id -ceq $id -and $moved.slotId -ceq $targetSlot -and $moved.status -ceq 'CONFIRMED') 'Reschedule did not preserve the appointment ID and move it.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $true $id
    Evidence 'PASS: rescheduling moved the same appointment to the second slot only after confirmation and released the first slot.'

    $stage = 'cancellation and final isolated database state'
    $cancel = Call-Tool 'cancel_appointment' @{appointmentId=$id}
    Assert-Proposal $cancel 'CANCEL'
    Assert-Result ($cancel.appointmentId -ceq $id -and $cancel.currentSlot.id -ceq $targetSlot) 'Cancellation proposal snapshot mismatch.'
    Assert-Slot $targetSlot $true $id
    $cancelled = Send-Request POST "$confirm/$($cancel.proposalId)/confirm" 200 $owner
    Assert-Result ($cancelled.id -ceq $id -and $cancelled.status -ceq 'CANCELLED') 'Cancellation confirmation failed.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    $proposalIds = "'$($book.proposalId)','$($move.proposalId)','$($cancel.proposalId)'"
    $finalCount = Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND patient_id='$patientId' AND doctor_id='$doctorId' AND slot_id='$targetSlot' AND reserved_slot_id IS NULL AND appointment_status='CANCELLED' AND cancelled_at IS NOT NULL AND consultation_fee=800.00;"
    $consumed = Read-Sql $appointment "SELECT COUNT(*) FROM appointment_proposals WHERE proposal_id IN ($proposalIds) AND patient_id='$patientId' AND consumed_at IS NOT NULL;"
    $receipts = Read-Sql $appointment @"
SELECT COUNT(*) FROM appointment_proposals p JOIN appointment_receipts r
    ON r.receipt_key=SHA2(CONCAT(p.user_id,':',CHAR(1),'proposal:',p.proposal_id),256)
WHERE p.proposal_id IN ($proposalIds) AND p.operation IN ('BOOK','RESCHEDULE') AND r.response_json IS NOT NULL;
"@
    Assert-Result ($finalCount -ceq '1' -and $consumed -ceq '3' -and $receipts -ceq '2' -and
        [long](Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($ids);") -eq ($baselineCount + 1)) 'Final appointment and proposal counts are inconsistent.'
    Evidence "PASS: cancellation confirmed for $id. Exactly one new cancelled appointment, three consumed proposals, two completed idempotency receipts, and both slots available without active reservations."
    Evidence 'PASS: Phase 9.1 essential live MCP verification complete.'
} catch {
    # Log only known diagnostic messages, never raw downstream bodies or credential prompts.
    Evidence "FAIL [$stage] $($_.Exception.Message)"
    throw
} finally {
    foreach ($process in $processes) {
        try { Stop-OwnedProcess $process } finally { $process.Dispose() }
    }
    foreach ($stream in $streams) {
        try { $stream.Copy.GetAwaiter().GetResult() } finally { $stream.File.Dispose() }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
    $http.Dispose()
}
