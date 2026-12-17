[CmdletBinding()]
param(
    [Parameter(Mandatory)][Guid] $BookingSlot,
    [Parameter(Mandatory)][Guid] $DestinationSlot,
    [switch] $InspectFailedAttempt,
    [switch] $ResumeAfterTurn5
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
Add-Type -AssemblyName System.Net.Http

$originalLog = Join-Path $PSScriptRoot 'phase-10.1-verification.log'
$originalMarker = Join-Path $PSScriptRoot 'phase-10.1-writes.started.log'
$log = if ($InspectFailedAttempt) { Join-Path $PSScriptRoot 'phase-10.1-readonly.log' }
       elseif ($ResumeAfterTurn5) { Join-Path $PSScriptRoot 'phase-10.1-continuation.log' }
       else { $originalLog }
$writeMarker = if ($ResumeAfterTurn5) { Join-Path $PSScriptRoot 'phase-10.1-continuation-writes.started.log' }
               else { $originalMarker }
$turnBudget = if ($ResumeAfterTurn5) { 3 } else { 7 }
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
$patientId = 'a4e13022-1dd5-49e3-b766-c97cf2919ac2'
$doctorId = '1835e06e-128b-4b63-b542-792666fc8115'
$ownerEmail = 'sanjay@example.test'
$otherEmail = 'vardhan@gmail.com'
$sourceSlot = $BookingSlot.ToString()
$targetSlot = $DestinationSlot.ToString()
$ids = "'$sourceSlot','$targetSlot'"
$guidPattern = '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$'
$gateway = 'http://127.0.0.1:8080/api/v1'
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$assistantOutput = [Collections.Generic.List[System.Threading.Tasks.Task[string]]]::new()
$handler = [Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$handler.UseProxy = $false
$http = [Net.Http.HttpClient]::new($handler)
$http.Timeout = [TimeSpan]::FromSeconds(25)
$stage = 'preflight'
$script:providerTurns = 0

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
        if ($ResumeAfterTurn5) {
            Evidence "INFO: re-enter the existing password for $($account.User). Resets are disabled during continuation."
            continue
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
        if ($process.HasExited) { throw "$module exited during startup. " }
        try {
            if ((Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2).status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Milliseconds 750
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$module did not reach UP. "
}


function Start-App([string] $module, [int] $port, $account = $null) {
    $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
    $argsText = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port={1} --spring.flyway.enabled=false --logging.level.root=INFO' -f $jar,$port
    $info = New-ExecutableStartInfo $java $argsText
    $child = $info.EnvironmentVariables
    foreach ($name in 'GEMINI_API_KEY','GOOGLE_API_KEY','GOOGLE_APPLICATION_CREDENTIALS',
            'DOCTOR_IDENTITY_TOKEN','DOCTOR_PUBLICATION_TOKEN','APPOINTMENT_BILLING_TOKEN','MCP_APPOINTMENT_PROPOSAL_TOKEN') {
        $child.Remove($name)
    }
    $child['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    $child['PATIENT_SERVICE_URL'] = 'http://127.0.0.1:8081'
    $child['DOCTOR_SERVICE_URL'] = 'http://127.0.0.1:8082'
    $child['APPOINTMENT_SERVICE_URL'] = 'http://127.0.0.1:8083'
    $child['ASSISTANT_SERVICE_URL'] = 'http://127.0.0.1:8086'
    $child['MCP_SERVER_URL'] = 'http://127.0.0.1:8085/mcp'
    $child['APPOINTMENT_BILLING_DELIVERY_ENABLED'] = 'false'
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    if ($module -in @('appointment-service','mcp-server')) {
        Set-ChildPassword $info 'MCP_APPOINTMENT_PROPOSAL_TOKEN' $proposalToken
    }
    if ($module -ceq 'ai-assistant-service') { Set-ChildPassword $info 'GEMINI_API_KEY' $geminiKey }
    if ($account) {
        $prefix = $account.Prefix
        $child["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3307/$($account.Schema)?sslMode=REQUIRED"
        $child["${prefix}_DB_USERNAME"] = $account.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $account.Secret
    }
    $process = [Diagnostics.Process]::Start($info)
    $processes.Add($process)
    # Only allowlisted model rejection categories are copied to evidence after cleanup.
    if ($module -ceq 'ai-assistant-service') { $assistantOutput.Add($process.StandardOutput.ReadToEndAsync()) }
    else { $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null) }
    $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
    Wait-Healthy $process $module $port
    Evidence "PASS: $module healthy on loopback port $port."
}

function Send-Request([string] $method, [string] $url, [int] $expected, [string] $bearer = '',
        $body = $null) {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), $url)
    try {
        if ($bearer) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $bearer) }
        if ($null -ne $body) {
            $request.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Depth 8 -Compress), [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $http.SendAsync($request).GetAwaiter().GetResult()
        try {
            $status = [int]$response.StatusCode
            if ($status -ne $expected) {
                $code = $null
                try {
                    $problem = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
                    if ($problem.PSObject.Properties['code'] -and [string]$problem.code -cmatch '^[A-Z_]{1,40}$') {
                        $code = $problem.code
                    }
                } catch {}
                $suffix = if ($code) { " [$code]" } else { '' }
                throw "$method $(([Uri]$url).AbsolutePath) returned HTTP $status, expected $expected.$suffix"
            }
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
            if ($_.Exception.Message -notmatch '^POST /api/v1/auth/login returned HTTP 401, expected 200\.') { throw }
            Evidence "FAIL: $label login rejected. Re-enter the existing password."
        } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
    }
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


function Inspect-FailedBooking {
    Assert-IsolatedRoot $mysql $memory $rootSecret $uuid $mainUuid $data
    Assert-Result ((Test-Path -LiteralPath $originalMarker) -and
        [bool](Select-String -Path $originalLog -SimpleMatch 'FAIL [booking proposal and chat confirmation rejection]' -Quiet)) 'The original failed booking checkpoint is required.'
    # The write gate was logged at 22:43:46 IST, or 17:13:46 UTC.
    $statement = @"
START TRANSACTION READ ONLY;
USE medislot_phase6_appointment;
SELECT
 (SELECT COUNT(*) FROM appointment_proposals WHERE patient_id='$patientId' AND expires_at >= '2026-12-12 17:13:46'),
 (SELECT COUNT(*) FROM appointments WHERE patient_id='$patientId' AND booked_at >= '2026-12-12 17:13:46'),
 (SELECT COUNT(*) FROM appointment_receipts r JOIN appointment_proposals p
     ON r.receipt_key=SHA2(CONCAT(p.user_id,':',CHAR(1),'proposal:',p.proposal_id),256)
     WHERE p.patient_id='$patientId' AND p.expires_at >= '2026-12-12 17:13:46'),
 (SELECT COUNT(*) FROM appointment_receipts WHERE response_json IS NULL AND
     (request_input='BOOK:$sourceSlot' OR (request_input LIKE 'RESCHEDULE:%' AND RIGHT(request_input,36)='$targetSlot'))),
 (SELECT COUNT(*) FROM appointments WHERE reserved_slot_id IN ($ids)),
 (SELECT COUNT(*) FROM appointment_slots WHERE slot_id IN ($ids) AND slot_status='AVAILABLE' AND schedule_retired=0);
COMMIT;
"@
    $state = Invoke-MySqlQuery $mysql $memory $rootSecret $statement
    Evidence "INFO: checkpoint counts (proposals, appointments, proposal-linked receipts, unfinished matching receipts, active reservations, available slots): $state"
    Assert-Result ($state -ceq "0`t0`t0`t0`t0`t2") 'Unexpected database state at the failed booking checkpoint. Stop before any continuation.'
    Evidence 'PASS: guarded read-only check found no failed-turn proposals, appointments or receipts, and both slots are available.'
}

function Send-Chat([string] $message, [string] $bearer, [string] $conversationId = '',
        [int] $status = 200, [switch] $ProviderTurn) {
    if ($ProviderTurn) {
        Assert-Result ($script:providerTurns -lt $turnBudget) 'Planned Gemini call budget reached.'
        $script:providerTurns++
        Evidence "INFO: submitting planned Gemini turn $($script:providerTurns) of $turnBudget."
    }
    $body = @{ message=$message }
    if ($conversationId) { $body.conversationId = $conversationId }
    $reply = Send-Request POST "$gateway/assistant/messages" $status $bearer $body
    if ($status -eq 200) {
        Assert-Result ($reply.conversationId -match $guidPattern -and
            (!$conversationId -or $reply.conversationId -ceq $conversationId)) 'Conversation ID did not match the request.'
        return $reply
    }
}

function Assert-ChatProposal($reply, [string] $operation) {
    Assert-Result ($reply.status -ceq 'CONFIRMATION_REQUIRED' -and [bool]$reply.PSObject.Properties['proposal']) "Assistant did not return a $operation proposal."
    $proposal = $reply.proposal
    Assert-Result ($proposal.operation -ceq $operation -and $proposal.proposalId -match $guidPattern -and
        [DateTimeOffset]$proposal.expiresAt -gt [DateTimeOffset]::UtcNow) "Invalid $operation proposal."
    Evidence "PASS: $operation proposal $($proposal.proposalId) requires separate confirmation."
    return $proposal
}

$passed = $false
try {
    Evidence "START: Phase 10.1. Approved booking slot $sourceSlot and destination $targetSlot."
    Assert-Result ($sourceSlot -ceq '2ed7624f-9357-46d8-bf7a-d0d69b587644' -and
        $targetSlot -ceq 'a721fc56-0067-4434-8281-8c0f70f3f17a') 'This verifier is scoped to the proposed December 27 slots.'
    Assert-Result (!($InspectFailedAttempt -and $ResumeAfterTurn5)) 'Choose inspection or continuation.'
    if ($InspectFailedAttempt) {
        $stage = 'read-only failed booking inspection'
        $rootSecret = Connect-IsolatedRoot
        Inspect-FailedBooking
        return
    }
    Assert-Result (!(Test-Path -LiteralPath $writeMarker)) 'A prior run reached the write gate. Inspect its evidence before attempting a continuation.'
    Assert-Result (!(netstat -ano -p tcp | Select-String ':(8080|8081|8082|8083|8085|8086)\s+\S+\s+LISTENING')) 'The six required application ports must be free.'
    Assert-Result ([bool](netstat -ano -p tcp | Select-String '\s127\.0\.0\.1:3307\s+\S+\s+LISTENING')) 'The existing isolated MySQL listener is required.'
    foreach ($module in 'patient-service','doctor-service','appointment-service','api-gateway','mcp-server','ai-assistant-service') {
        Assert-Result (Test-Path -LiteralPath (Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar")) "$module packaged JAR is missing."
    }
    if ($ResumeAfterTurn5) {
        $inspectionLog = Join-Path $PSScriptRoot 'phase-10.1-readonly.log'
        Assert-Result ([bool](Select-String -LiteralPath $inspectionLog -SimpleMatch 'PASS: guarded read-only check found no failed-turn proposals' -Quiet)) 'The read-only failed-turn checkpoint is required.'
    }
    $livePhrase = if ($ResumeAfterTurn5) { 'VERIFY PHASE 10.1 CONTINUATION' } else { 'VERIFY PHASE 10.1 LIVE' }
    if ((Read-Host "Type $livePhrase only after approving this $turnBudget-call paid Gemini run") -cne $livePhrase) {
        Evidence 'STOP: the live run was not approved at the local gate.'
        return
    }

    $stage = 'isolated identity and scoped credentials'
    $rootSecret = Connect-IsolatedRoot
    Evidence "PASS: authenticated existing isolated MySQL on 3307, UUID $uuid."
    foreach ($account in @($patient,$doctor,$appointment)) { Connect-ScopedAccount $account }

    $stage = 'read-only history, fixtures and exact slot windows'
    $historySql = "SELECT GROUP_CONCAT(CONCAT(version,':',success) ORDER BY installed_rank) FROM flyway_schema_history;"
    $history = Read-Sql $appointment $historySql
    Assert-Result ($history -ceq '1:1,2:1,3:1,4:1,5:1') 'Existing Appointment V5 history is required.'
    Assert-Result ((Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='086336ef-32b0-43d4-9c5f-3ee7dc07619c' AND patient_id='$patientId' AND doctor_id='$doctorId' AND appointment_status='CANCELLED' AND consultation_fee=800.00;") -ceq '1') 'The approved history fixture is absent.'
    $fixture = Read-Sql $patient "SELECT COUNT(*) FROM users u JOIN patients p ON p.user_id=u.user_id WHERE u.active=1 AND u.role='PATIENT' AND ((BINARY u.email='$ownerEmail' AND p.patient_id='$patientId' AND BINARY p.full_name='Sanjay') OR (BINARY u.email='$otherEmail' AND p.patient_id<>'$patientId' AND BINARY p.full_name='vardhan'));"
    Assert-Result ($fixture -ceq '2') 'The approved patient fixtures are unavailable.'
    Assert-Result ((Read-Sql $doctor "SELECT COUNT(*) FROM doctors WHERE doctor_id='$doctorId' AND BINARY full_name='Dr. Shreyas Kulkarni' AND specialization='Cardiology' AND active=1 AND consultation_fee=800.00;") -ceq '1') 'The approved cardiologist and fee are unavailable.'
    $slotSql = @"
SELECT COUNT(*) FROM appointment_slots WHERE doctor_id='$doctorId' AND schedule_retired=0
AND slot_status='AVAILABLE' AND start_at>UTC_TIMESTAMP(6) + INTERVAL 5 MINUTE
AND ((slot_id='$sourceSlot' AND start_at='2026-12-27 04:30:00' AND end_at='2026-12-27 05:00:00')
OR (slot_id='$targetSlot' AND start_at='2026-12-27 05:00:00' AND end_at='2026-12-27 05:30:00'));
"@
    Assert-Result ((Read-Sql $appointment $slotSql) -ceq '2') 'The two approved slots are no longer available at the approved times.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    $appointmentCountSql = "SELECT COUNT(*) FROM appointments WHERE slot_id IN ($ids);"
    $proposalCountSql = "SELECT COUNT(*) FROM appointment_proposals WHERE patient_id='$patientId';"
    $beforeAppointments = [long](Read-Sql $appointment $appointmentCountSql)
    $beforeProposals = [long](Read-Sql $appointment $proposalCountSql)
    Evidence 'PASS: existing V5, Sanjay and vardhan, Dr. Shreyas Kulkarni at INR 800.00 and both approved slots verified.'

    $stage = 'masked secrets and temporary service startup'
    $signingKey = Read-Secret 'Existing isolated JWT signing key'
    do {
        $proposalToken = Read-Secret 'Existing MCP proposal service token'
        if ($proposalToken.Length -lt 32) { Write-Host 'Re-enter the existing MCP proposal token of at least 32 characters.' }
    } until ($proposalToken.Length -ge 32)
    $geminiKey = Read-Secret 'Existing paid-tier GEMINI_API_KEY'
    Start-App 'patient-service' 8081 $patient
    Start-App 'doctor-service' 8082 $doctor
    Start-App 'appointment-service' 8083 $appointment
    Start-App 'api-gateway' 8080
    Start-App 'mcp-server' 8085
    Start-App 'ai-assistant-service' 8086
    $owner = Get-Login 'Sanjay' $ownerEmail
    $conversation = ''
    if (!$ResumeAfterTurn5) {
        $other = Get-Login 'vardhan' $otherEmail

        $stage = 'Gemini connectivity and cardiologist discovery'
        Send-Chat 'Find doctors in cardiology.' '' -status 401
        $search = Send-Chat 'Find doctors in cardiology.' $owner -ProviderTurn
        $conversation = $search.conversationId
        $match = @($search.results.doctors | Where-Object doctorId -CEQ $doctorId)
        Assert-Result ($search.status -ceq 'ANSWERED' -and $match.Count -eq 1 -and
            $match[0].fullName -ceq 'Dr. Shreyas Kulkarni' -and $match[0].specialization -eq 'Cardiology') 'Gemini and MCP did not return the approved cardiologist.'
        Evidence "PASS: real Gemini tool selection and authenticated MCP discovery verified. Conversation $conversation."

        $stage = 'cross-patient conversation isolation'
        Send-Chat 'Show my appointments.' $other $conversation -status 404
        Evidence 'PASS: vardhan received HTTP 404 when using Sanjay''s conversation. Unauthenticated chat returned HTTP 401.'

        $stage = 'doctor details and available slots with follow-ups'
        $details = Send-Chat "Show doctor details for $doctorId." $owner $conversation -ProviderTurn
        $profile = @($details.results.doctors)
        Assert-Result ($details.status -ceq 'ANSWERED' -and $profile.Count -eq 1 -and
            $profile[0].doctorId -ceq $doctorId -and [decimal]$profile[0].consultationFee -eq 800 -and
            $profile[0].currency -ceq 'INR') 'Doctor details or consultation fee did not match.'
        $availability = Send-Chat 'Show available slots for this doctor on 2026-12-27.' $owner $conversation -ProviderTurn
        $source = @($availability.results.slots | Where-Object id -CEQ $sourceSlot)
        $destination = @($availability.results.slots | Where-Object id -CEQ $targetSlot)
        Assert-Result ($availability.status -ceq 'ANSWERED' -and $source.Count -eq 1 -and $destination.Count -eq 1 -and
            $source[0].doctorId -ceq $doctorId -and $destination[0].doctorId -ceq $doctorId -and
            [DateTimeOffset]$source[0].startsAt -eq [DateTimeOffset]'2026-12-27T04:30:00Z' -and
            [DateTimeOffset]$source[0].endsAt -eq [DateTimeOffset]'2026-12-27T05:00:00Z' -and
            [DateTimeOffset]$destination[0].startsAt -eq [DateTimeOffset]'2026-12-27T05:00:00Z' -and
            [DateTimeOffset]$destination[0].endsAt -eq [DateTimeOffset]'2026-12-27T05:30:00Z') 'The availability reply did not match the approved slots.'
        Evidence 'PASS: doctor details and availability followed the same conversation and matched the approved INR 800.00 fee and windows.'

        $stage = 'patient-owned history'
        $historyReply = Send-Chat 'Show my appointments.' $owner $conversation -ProviderTurn
        $historyRecords = @($historyReply.results.appointments)
        $fixtureRow = @($historyRecords | Where-Object id -CEQ '086336ef-32b0-43d4-9c5f-3ee7dc07619c')
        Assert-Result ($historyReply.status -ceq 'ANSWERED' -and $fixtureRow.Count -eq 1 -and
            $fixtureRow[0].status -ceq 'CANCELLED') 'Assistant history did not contain the expected patient-owned fixture.'
        $historyIds = @($historyRecords | ForEach-Object {
            Assert-Result ($_.id -match $guidPattern -and !$_.PSObject.Properties['patientId']) 'History returned an invalid or unnecessary field.'
            "'$($_.id)'"
        }) -join ','
        Assert-Result ([long](Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id IN ($historyIds) AND patient_id='$patientId';") -eq $historyRecords.Count) 'History contains a non-owned or duplicate appointment.'
        Evidence 'PASS: patient history contained only Sanjay-owned appointments and omitted patient IDs.'
    }

    $stage = 'approved application write gate'
    Assert-Result ((Read-Sql $appointment $slotSql) -ceq '2') 'An approved slot changed during the read checks.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    Write-Host "Approved scope: Sanjay books $sourceSlot at 10:00 IST, reschedules to $targetSlot at 10:30 IST, then cancels the same appointment. INR 800.00."
    Write-Host 'Approve three proposal UUIDs, one appointment UUID and two server-derived receipt keys. No new schedule is needed.'
    if ((Read-Host 'Type VERIFY PHASE 10.1 WRITES to authorize only the displayed application writes') -cne 'VERIFY PHASE 10.1 WRITES') {
        Evidence 'STOP: application writes were declined. Read checks passed.'
        return
    }
    $null = New-Item -ItemType File -Path $writeMarker -Value "Write gate passed $(Get-Date -Format o). See $log."
    Evidence 'PASS: explicit local gate accepted the approved application writes.'

    $stage = 'booking proposal and chat confirmation rejection'
    $bookingReply = Send-Chat "Book slot $sourceSlot." $owner $conversation -ProviderTurn
    $conversation = $bookingReply.conversationId
    $book = Assert-ChatProposal $bookingReply 'BOOK'
    Assert-Result ($book.destinationSlot.id -ceq $sourceSlot) 'Booking proposal selected another slot.'
    $yes = Send-Chat 'yes' $owner $conversation
    Assert-Result ($yes.status -ceq 'NEEDS_CLARIFICATION' -and !$yes.PSObject.Properties['proposal']) 'Conversational confirmation returned an unexpected result.'
    Assert-Slot $sourceSlot $false
    Assert-Result ([long](Read-Sql $appointment $appointmentCountSql) -eq $beforeAppointments -and
        [long](Read-Sql $appointment $proposalCountSql) -eq ($beforeProposals + 1)) 'The booking proposal or chat confirmation had unexpected side effects.'
    Evidence 'PASS: booking proposal and conversational yes left the slot unreserved. No appointment or extra proposal was created.'

    $stage = 'explicit Gateway booking confirmation'
    $confirm = "$gateway/appointment-proposals"
    if (!$ResumeAfterTurn5) { Send-Request POST "$confirm/$($book.proposalId)/confirm" 404 $other }
    $booked = Send-Request POST "$confirm/$($book.proposalId)/confirm" 200 $owner
    $id = $booked.id
    Assert-Result ($id -match $guidPattern -and $booked.patientId -ceq $patientId -and $booked.doctorId -ceq $doctorId -and
        $booked.slotId -ceq $sourceSlot -and $booked.status -ceq 'CONFIRMED' -and
        [decimal]$booked.consultationFee -eq 800 -and $booked.currency -ceq 'INR') 'Confirmed booking did not match the approved appointment.'
    Assert-Slot $sourceSlot $true $id
    Evidence "PASS: Gateway confirmed booking $id at INR 800.00 for Sanjay."

    $stage = 'rescheduling proposal and confirmation'
    $move = Assert-ChatProposal (Send-Chat "Reschedule appointment $id to slot $targetSlot." $owner $conversation -ProviderTurn) 'RESCHEDULE'
    Assert-Result ($move.appointmentId -ceq $id -and $move.currentSlot.id -ceq $sourceSlot -and
        $move.destinationSlot.id -ceq $targetSlot) 'Rescheduling proposal did not match the approved slots.'
    Assert-Slot $sourceSlot $true $id
    Assert-Slot $targetSlot $false
    $moved = Send-Request POST "$confirm/$($move.proposalId)/confirm" 200 $owner
    Assert-Result ($moved.id -ceq $id -and $moved.slotId -ceq $targetSlot -and $moved.status -ceq 'CONFIRMED') 'Rescheduling did not move the expected appointment.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $true $id
    Evidence 'PASS: rescheduling used the same appointment and changed the reservation only after confirmation.'

    $stage = 'cancellation proposal and final reservation checks'
    $cancel = Assert-ChatProposal (Send-Chat "Cancel appointment $id." $owner $conversation -ProviderTurn) 'CANCEL'
    Assert-Result ($cancel.appointmentId -ceq $id -and $cancel.currentSlot.id -ceq $targetSlot) 'Cancellation proposal did not match the approved appointment.'
    Assert-Slot $targetSlot $true $id
    $cancelled = Send-Request POST "$confirm/$($cancel.proposalId)/confirm" 200 $owner
    Assert-Result ($cancelled.id -ceq $id -and $cancelled.status -ceq 'CANCELLED') 'Cancellation confirmation failed.'
    Assert-Slot $sourceSlot $false
    Assert-Slot $targetSlot $false
    $proposalIds = "'$($book.proposalId)','$($move.proposalId)','$($cancel.proposalId)'"
    $consumed = Read-Sql $appointment "SELECT COUNT(*) FROM appointment_proposals WHERE proposal_id IN ($proposalIds) AND patient_id='$patientId' AND consumed_at IS NOT NULL;"
    $cancelledRow = Read-Sql $appointment "SELECT COUNT(*) FROM appointments WHERE appointment_id='$id' AND patient_id='$patientId' AND doctor_id='$doctorId' AND slot_id='$targetSlot' AND reserved_slot_id IS NULL AND appointment_status='CANCELLED' AND consultation_fee=800.00;"
    $receipts = Read-Sql $appointment @"
SELECT COUNT(*) FROM appointment_proposals p JOIN appointment_receipts r
    ON r.receipt_key=SHA2(CONCAT(p.user_id,':',CHAR(1),'proposal:',p.proposal_id),256)
WHERE p.proposal_id IN ($proposalIds) AND p.operation IN ('BOOK','RESCHEDULE') AND r.response_json IS NOT NULL;
"@
    Assert-Result ($consumed -ceq '3' -and $receipts -ceq '2' -and $cancelledRow -ceq '1' -and
        [long](Read-Sql $appointment $appointmentCountSql) -eq ($beforeAppointments+1) -and
        [long](Read-Sql $appointment $proposalCountSql) -eq ($beforeProposals+3) -and
        (Read-Sql $appointment $historySql) -ceq $history -and $script:providerTurns -eq $turnBudget) 'Final counts, migration history or call budget did not match.'
    Evidence "PASS: appointment $id cancelled. One new appointment, exactly three consumed proposals, two completed receipts, both slots released, and $turnBudget planned Gemini turns submitted."
    $passed = $true
} catch {
    Evidence "FAIL [$stage] $($_.Exception.Message)"
    throw
} finally {
    $cleanupFailed = $false
    foreach ($process in $processes) {
        try { Stop-OwnedProcess $process }
        catch {
            $cleanupFailed = $true
            Evidence "FAIL: temporary service PID $($process.Id) did not stop."
        } finally { $process.Dispose() }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
    $http.Dispose()
    foreach ($output in $assistantOutput) {
        if ($output.IsCompleted -and !$output.IsFaulted -and !$output.IsCanceled) {
            $pattern = 'Assistant rejected model tool call \((CALL_COUNT|TOOL_NAME|SPECIALIZATION|ARGUMENT_JSON|ARGUMENT_FIELD|ARGUMENT_VALUE|OPAQUE_REFERENCE|DIRECT_EXECUTION)\)'
            foreach ($diagnostic in [regex]::Matches($output.Result, $pattern)) {
                Evidence "INFO: Assistant model tool rejection category $($diagnostic.Groups[1].Value)."
            }
        }
    }
    if ($processes.Count -gt 0 -and !$cleanupFailed) { Evidence 'PASS: stopped all temporary services owned by this verifier.' }
    if ($cleanupFailed) { throw 'Temporary service cleanup failed.' }
    if ($passed) { Evidence 'PASS: Phase 10.1 essential live Gemini and MCP verification complete.' }
}
