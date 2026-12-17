[CmdletBinding(DefaultParameterSetName = 'Live')]
param(
    [Parameter(ParameterSetName = 'Offline')][switch] $CheckOnly,
    [Parameter(ParameterSetName = 'ReadOnly')][switch] $ReadOnly,
    [Parameter(Mandatory, ParameterSetName = 'Resume')][switch] $Resume,
    [Parameter(Mandatory, ParameterSetName = 'FixtureValidation')][switch] $ValidateFixtures,
    [Parameter(ParameterSetName = 'Live')]
    [Parameter(Mandatory, ParameterSetName = 'Resume')]
    [Parameter(Mandatory, ParameterSetName = 'FixtureValidation')][string] $FixtureFile
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.Live.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.Fixtures.ps1')
. (Join-Path $PSScriptRoot 'Verification.Phase5.Resume.ps1')

$modules = @{ gateway = 'api-gateway'; patient = 'patient-service'; doctor = 'doctor-service'; appointment = 'appointment-service' }
$ports = @{ gateway = 8080; patient = 8081; doctor = 8082; appointment = 8083 }
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$phase5Diagnostics = [Collections.Generic.List[object]]::new()
$passwords = @{}
$jars = @{}
$driver = $null
$report = $null
$http = $null
$stage = 'credential-free preflight'

function Start-AuthorizedServices {
    $script:stage = 'existing authorized admin credentials'
    $adminEmail = Read-Host 'Existing authorized ADMIN email'
    if (!$adminEmail.Trim() -or ($Resume -and $adminEmail.Trim() -ine 'admin@gmail.com')) {
        throw 'An authorized existing administrator is required.'
    }
    $adminPassword = Read-Host 'Existing authorized ADMIN password' -AsSecureString
    try {
        if (!$adminPassword.Length) { throw 'An existing admin password is required.' }
        $script:jwtKey = New-RandomSecret
        $script:identitySecret = New-RandomSecret
        $script:publicationSecret = New-RandomSecret
        $handler = [Net.Http.HttpClientHandler]::new()
        $handler.AllowAutoRedirect = $false
        $handler.UseProxy = $false
        $script:http = [Net.Http.HttpClient]::new($handler)
        $http.Timeout = [TimeSpan]::FromSeconds(35)
        Assert-Phase5PortsFree
        $null = Start-ServiceJar 'patient'
        $null = Start-ServiceJar 'gateway'
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($adminPassword)
        try {
            $admin = Test-Api 'existing admin login' 200 8080 'POST' '/api/v1/auth/login' @{
                email = $adminEmail
                password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
            } -Json
        } finally {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
        }
        $claims = Read-JwtClaims $admin.accessToken
        Assert-Passed ($claims.role -ceq 'ADMIN' -and
            (!$Resume -or $claims.sub -ceq 'b1b788fa-7597-4bb0-a957-42ecc9ab98f7')) 'existing authorized ADMIN confirmed'
        $script:appointment = Start-ServiceJar 'appointment'
        $null = Start-ServiceJar 'doctor'
        Write-Result 'PASS: database services started with Flyway disabled and Hibernate validation enabled.'
        return [string]$admin.accessToken
    } finally {
        $adminPassword.Dispose()
    }
}

function Test-Directory([string] $adminToken, $approved, [hashtable] $fixturePasswords) {
    $directory = '/api/v1/doctors'
    $patient = @{ email = $approved.Patient.Email; password = $fixturePasswords['New patient'] }
    $doctorOne = @{ email = $approved.DoctorA.Email; password = $fixturePasswords['New Doctor A'] }
    $doctorTwo = @{ email = $approved.DoctorB.Email; password = $fixturePasswords['New Doctor B'] }
    foreach ($fixture in $patient, $doctorOne, $doctorTwo) { Write-Result "Fixture email $($fixture.email)" }

    $registration = Test-Api 'fictional patient registration' 201 8080 'POST' '/api/v1/auth/register' @{
        email = $patient.email; password = $patient.password; displayName = $approved.Patient.DisplayName
    } -Json
    $null = Get-FixtureId $registration.userId 'patient account'
    $null = Get-FixtureId $registration.patientId 'patient profile'
    $loginPath = '/api/v1/auth/login'
    $patientToken = (Test-Api 'patient login' 200 8080 'POST' $loginPath $patient -Json).accessToken
    $adminPath = '/api/v1/admin/doctor-accounts'
    $accountOne = Test-Api 'admin provisions first fictional doctor' 201 8080 'POST' $adminPath $doctorOne $adminToken -Json
    $subjectOne = Get-FixtureId $accountOne.userId 'first doctor account'
    $accountTwo = Test-Api 'admin provisions second fictional doctor' 201 8080 'POST' $adminPath $doctorTwo $adminToken -Json
    $subjectTwo = Get-FixtureId $accountTwo.userId 'second doctor account'
    $tokenOne = (Test-Api 'first doctor login' 200 8080 'POST' $loginPath $doctorOne -Json).accessToken
    $tokenTwo = (Test-Api 'second doctor login' 200 8080 'POST' $loginPath $doctorTwo -Json).accessToken

    $profileA = $approved.DoctorA.Profile
    $profileB = $approved.DoctorB.Profile
    Test-Api 'patient cannot create a doctor profile' 403 8080 'POST' $directory $profileA $patientToken
    $firstProfile = Test-Api 'first doctor creates clinical profile' 201 8080 'POST' $directory $profileA $tokenOne -Json
    $doctorId = Get-FixtureId $firstProfile.doctorId 'first clinical profile'
    $secondProfile = Test-Api 'second doctor creates clinical profile' 201 8080 'POST' $directory $profileB $tokenTwo -Json
    $otherId = Get-FixtureId $secondProfile.doctorId 'second clinical profile'
    $script:stage = 'committed login-to-doctor links'
    $null = Invoke-Jdbc 'VerifyPhase5.java' "links doctor $doctorId $subjectOne" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    $null = Invoke-Jdbc 'VerifyPhase5.java' "links doctor $otherId $subjectTwo" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    Write-Result 'PASS: committed doctor profiles link to their respective login UUIDs.'
    Test-Api 'duplicate clinical profile rejected' 409 8080 'POST' $directory $profileA $tokenOne -ErrorCode 'DUPLICATE_DOCTOR_PROFILE'
    $profilePath = "$directory/$doctorId"
    $profile = Test-Api 'patient retrieves active clinical profile' 200 8080 'GET' $profilePath -token $patientToken -Json
    Assert-Passed ($profile.doctorId -ceq $doctorId -and $profile.specialization -ceq $profileA.specialization) 'profile retrieval returns the intended fictional doctor'
    $allDoctors = Read-DoctorPages $patientToken
    Assert-Passed ($allDoctors.ContainsKey($doctorId) -and $allDoctors.ContainsKey($otherId)) 'unfiltered size-one pagination returns both approved profiles without duplicates'
    $filteredA = Read-DoctorPages $patientToken $profileA.specialization
    $filteredB = Read-DoctorPages $patientToken $profileB.specialization
    Assert-Passed ($filteredA.ContainsKey($doctorId) -and $filteredB.ContainsKey($otherId)) 'each case-insensitive specialization filter returns its approved profile'
    if ($profileA.specialization -ine $profileB.specialization) {
        Assert-Passed (!$filteredA.ContainsKey($otherId) -and !$filteredB.ContainsKey($doctorId)) 'each specialization filter excludes the other approved doctor'
    }
    Test-Api 'oversized page rejected' 400 8080 'GET' "${directory}?size=101" -token $patientToken
    $patch = @{ consultationFee = $approved.UpdatedFee }
    Test-Api 'other doctor cannot modify the profile through Gateway' 403 8080 'PATCH' $profilePath $patch $tokenTwo
    Test-Api 'other doctor cannot modify the profile directly' 403 8082 'PATCH' $profilePath $patch $tokenTwo
    $updated = Test-Api 'owner can update profile' 200 8080 'PATCH' $profilePath $patch $tokenOne -Json
    $expectedFee = $approved.UpdatedFee.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture)
    Assert-Passed ($updated.consultationFee -ceq $expectedFee -and $updated.currency -ceq 'INR') 'profile update returns the approved INR fee'

    $schedulePath = "$profilePath/schedule"
    $signatureStart = $tokenOne.LastIndexOf('.') + 1
    $replacement = if ($tokenOne[$signatureStart] -ceq 'A') { 'B' } else { 'A' }
    $tampered = $tokenOne.Substring(0, $signatureStart) + $replacement + $tokenOne.Substring($signatureStart + 1)
    $expired = New-ExpiredDoctorJwt $subjectOne $jwtKey
    foreach ($port in 8080, 8082) {
        Test-Api "missing JWT on port $port" 401 $port 'GET' $schedulePath
        Test-Api "expired JWT on port $port" 401 $port 'GET' $schedulePath -token $expired
        Test-Api "tampered JWT on port $port" 401 $port 'GET' $schedulePath -token $tampered
        Test-Api "patient denied schedule management on port $port" 403 $port 'GET' $schedulePath -token $patientToken
    }
    Test-Api 'owner can access direct doctor schedule' 200 8082 'GET' $schedulePath -token $tokenOne
    Test-Api 'other doctor cannot manage the schedule' 403 8080 'GET' $schedulePath -token $tokenTwo
    Test-Api 'Patient Service rejects identity request without service credential' 403 8081 'GET' '/internal/v1/accounts/doctor' -token $tokenOne
    return @{ DoctorId = $doctorId; SchedulePath = $schedulePath; Token = $tokenOne }
}

function Test-Publication($fixture, $approved) {
    $doctorId = $fixture.DoctorId
    $schedulePath = $fixture.SchedulePath
    $token = $fixture.Token
    $window = $approved.Initial.Request
    $date = $window.date
    $start = $approved.Initial.Start
    $end = $approved.Initial.End
    if ($fixture.ContainsKey('ScheduleId')) {
        $scheduleId = $fixture.ScheduleId
    } else {
        Test-Api 'reversed window rejected' 400 8080 'POST' $schedulePath $approved.ReversedProbe $token
        Test-Api 'misaligned window rejected' 400 8080 'POST' $schedulePath $approved.MisalignedProbe $token
        $created = Test-Api 'dated window publishes through Feign' 201 8080 'POST' $schedulePath $window $token -Json
        $scheduleId = Get-FixtureId $created.scheduleId 'schedule'
        Assert-Passed ($created.publicationStatus -ceq 'PUBLISHED' -and $created.schedule.active -and
            [DateTimeOffset]$created.schedule.startsAt -eq [DateTimeOffset]$start -and
            [DateTimeOffset]$created.schedule.endsAt -eq [DateTimeOffset]$end) 'returned window converts to the expected UTC endpoints'
        Test-Api 'overlapping schedule rejected' 409 8080 'POST' $schedulePath $window $token -ErrorCode 'SCHEDULE_OVERLAP'
    }
    $itemPath = "$schedulePath/$scheduleId"
    $shortEnd = $approved.Shortened.End
    if ($fixture.ContainsKey('ShorteningCheckpoint')) {
        $checkpoint = $fixture.ShorteningCheckpoint
        $shortSlots = $checkpoint.Rows
        $previous = $checkpoint.DoctorState
        $originalSlots = @($shortSlots[0..2]) + ($shortSlots[3] -creplace ' BLOCKED 1$', ' AVAILABLE 0')
    } else {
        $originalSlots = @(Get-Slots $doctorId $scheduleId)
        Assert-SlotSequence $originalSlots $start 4 4

        $receipt = Get-PublicationReceipt $doctorId
        Assert-Passed $receipt.accepted 'initial publication receipt is accepted'
        $command = @{ revision = $receipt.revision; commandId = $receipt.commandId; scheduleId = $scheduleId
            startsAt = $start; endsAt = $end; slotDurationMinutes = 30; active = $true }
        $internal = "/internal/v1/doctors/$doctorId/schedule-publications"
        Test-Api 'unauthenticated internal publication rejected' 401 8083 'PUT' $internal $command
        $replay = Test-Api 'authenticated replay returns recorded decision' 200 8083 'PUT' $internal $command $publicationSecret -Json
        $replayedSlots = @(Get-Slots $doctorId $scheduleId)
        Assert-Passed ($replay.accepted -and $replay.commandId -ceq $command.commandId -and
            $replay.revision -eq $command.revision -and ($replayedSlots -join '|') -ceq ($originalSlots -join '|')) 'identical command preserves the original four slot UUIDs and timestamps'

        $short = $approved.Shortened.Request
        Test-Api 'update reconciles published slots' 200 8080 'PUT' $itemPath $short $token
        $null = Get-PublicationReceipt $doctorId
        $shortSlots = @(Get-Slots $doctorId $scheduleId)
        Assert-SlotSequence $shortSlots $start 4 3
        $previous = @(Get-DoctorState $doctorId $date)
        $priorSchedules = @($previous | Where-Object { $_ -cmatch '^SCHEDULE ' })
        $shortEnd = $approved.Shortened.End
        Assert-Passed ($priorSchedules.Count -eq 1 -and $priorSchedules[0] -ceq
            "SCHEDULE $scheduleId $start $shortEnd 1") 'updated window is committed with the shortened UTC endpoint'

    }

    $shortReceipt = Get-PublicationReceipt $doctorId
    Assert-Passed ($shortReceipt.accepted -and "REVISION $($shortReceipt.revision)" -cin $previous -and
        @($previous -cmatch '^PENDING ').Count -eq 0) 'shortening receipt and approved revision agree'
    Stop-OwnedProcess $appointment
    Assert-Phase5PortsFree @(8083)
    $pending = Test-Api 'downstream outage returns publication pending' 202 8080 'PUT' $itemPath $window $token -Json
    Assert-Passed ($pending.publicationStatus -ceq 'PENDING' -and $pending.scheduleId -ceq $scheduleId) 'pending response identifies the existing schedule'
    $visible = @(Test-Api 'read approved schedule during outage' 200 8080 'GET' $schedulePath -token $token -Json)
    $visibleWindow = @($visible | Where-Object scheduleId -CEQ $scheduleId)
    Assert-Passed ($visibleWindow.Count -eq 1 -and [DateTimeOffset]$visibleWindow[0].endsAt -eq
        [DateTimeOffset]$shortEnd) 'approved window remains visible while publication is pending'
    $during = @(Get-DoctorState $doctorId $date)
    $duringSchedules = @($during | Where-Object { $_ -cmatch '^SCHEDULE |^REVISION ' })
    $previousApproved = @($previous | Where-Object { $_ -cmatch '^SCHEDULE |^REVISION ' })
    $pendingState = @($during | Where-Object { $_ -cmatch '^PENDING ' })
    $outageSlots = @(Get-Slots $doctorId $scheduleId)
    Assert-Passed ($pendingState.Count -eq 1 -and ($duringSchedules -join '|') -ceq ($previousApproved -join '|') -and
        ($outageSlots -join '|') -ceq ($shortSlots -join '|')) 'pending command leaves both committed schedule and slots intact'
    $script:appointment = Start-ServiceJar 'appointment'
    $retry = Test-Api 'pending publication retries after Appointment Service recovery' 200 8080 'POST' "$schedulePath/publication" -token $token -Json
    Assert-Passed ($retry.publicationStatus -ceq 'PUBLISHED' -and $retry.scheduleId -ceq $scheduleId) 'recovery acknowledges the pending window'
    $afterRetry = @(Get-DoctorState $doctorId $date)
    $recoverySchedules = @($afterRetry | Where-Object { $_ -cmatch '^SCHEDULE ' })
    $recoveredSlots = @(Get-Slots $doctorId $scheduleId)
    $recoveredReceipt = Get-PublicationReceipt $doctorId
    $pendingCommandId = $pendingState[0].Split(' ')[1]
    Assert-Passed (@($afterRetry | Where-Object { $_ -cmatch '^PENDING ' }).Count -eq 0 -and
        $recoverySchedules.Count -eq 1 -and $recoverySchedules[0] -ceq "SCHEDULE $scheduleId $start $end 1" -and
        ($recoveredSlots -join '|') -ceq ($originalSlots -join '|') -and
        $recoveredReceipt.accepted -and $recoveredReceipt.commandId -ceq $pendingCommandId -and
        $recoveredReceipt.revision -eq ($shortReceipt.revision + 1) -and
        "REVISION $($recoveredReceipt.revision)" -cin $afterRetry) 'retry accepts the same command, clears pending state and restores the original four slot UUIDs'

    $deactivated = Test-Api 'soft-deactivate the schedule' 200 8080 'DELETE' $itemPath -token $token -Json
    $deactivatedState = @(Get-DoctorState $doctorId $date)
    Assert-Passed (!$deactivated.schedule.active -and "SCHEDULE $scheduleId $start $end 0" -cin $deactivatedState) 'deactivated schedule row is retained with active false'
    Assert-SlotSequence @(Get-Slots $doctorId $scheduleId) $start 4 0
    $deactivatedReceipt = Get-PublicationReceipt $doctorId
    Assert-Passed ($deactivatedReceipt.accepted -and $deactivatedReceipt.revision -eq ($recoveredReceipt.revision + 1) -and
        "REVISION $($deactivatedReceipt.revision)" -cin $deactivatedState -and
        @($deactivatedState -cmatch '^PENDING ').Count -eq 0) 'deactivation advances both revisions and clears pending state'
    Test-DoctorConcurrency $doctorId $schedulePath $token $approved.ConcurrentA $approved.ConcurrentB
}

function Invoke-Phase5 {
    if ($Resume) {
        $script:stage = 'continuation approval and fixture hash'
        if ((Get-FileHash -LiteralPath $FixtureFile).Hash -cne '1C0DFCB904B9C6198A0A9B36EB0C205CFFF1F96A5336B3A31F60F3A8B1CC9D07') {
            throw 'Continuation requires the exact approved fixture file from the interrupted run.'
        }
        if ((Read-Host 'After separate approval, type AUTHORIZE PHASE5 CONTINUATION PREFLIGHT to allow temporary credentials, identifiers and read-only checks') -cne
                'AUTHORIZE PHASE5 CONTINUATION PREFLIGHT') {
            Write-Host 'Stopped before generating credentials or connecting to MySQL.'
            return
        }
    }
    $script:stage = 'credential-free preflight'
    $script:java = Get-Phase5Java
    Test-Packages
    $null = Invoke-Jdbc 'VerifyPhase5.java' 'check' '' ''
    Write-Result 'PASS: Java 25, four packaged JARs, packaged SQL, JDBC helper and free ports 8080-8083.'
    if ($CheckOnly) { return }
    $approved = $null
    if (!$ReadOnly) {
        $script:stage = 'fixture input validation'
        if (!$FixtureFile) {
            Write-Result 'Supply -FixtureFile with your exact fictional values. Use -ValidateFixtures to check them offline.'
            throw 'Fixture input is required.'
        }
        $approved = Read-FixtureFile $FixtureFile
        Write-Result 'PASS: fixture input, window alignment and UTC conversion.'
        if ($ValidateFixtures) { return }
    }

    $reportName = if ($ReadOnly) { 'phase-5.1-verification-read-only.log' } else {
        "phase-5.1-verification-$([guid]::NewGuid().ToString('N')).log"
    }
    $script:report = Join-Path $PSScriptRoot $reportName
    Write-Result "Phase 5.1 verification started $(Get-Date -Format o)"
    Write-Result 'PASS: credential-free preflight'
    $versions = @{}
    foreach ($owner in 'patient', 'doctor', 'appointment') {
        $script:stage = "$owner runtime account read-only preflight"
        $passwords[$owner] = Read-MySqlPassword "medislot_$owner"
        $null = Invoke-Jdbc 'VerifyMySql.java' "preflight $owner" $owner 'MEDISLOT_VERIFY_PASSWORD'
        $versions[$owner] = Get-DatabaseVersion $owner
        Write-Result "PASS: $owner TLS JDBC, exact scoped grants, cross-schema denial and clean V$($versions[$owner]) metadata and history."
    }
    if ($ReadOnly) {
        Write-Result 'PASS: read-only preflight complete.'
        return
    }
    $script:stage = 'V2 prerequisite'
    if ($versions.doctor -ne 2 -or $versions.appointment -ne 2) {
        Write-Result 'STOPPED: separately approved V2 is required for both Doctor and Appointment. No services started.'
        throw 'V2 prerequisites are incomplete.'
    }
    if ($Resume) {
        $null = Start-AuthorizedServices
        $fixture = Test-ExistingFixtures $approved
        $checkpoint = Confirm-ShorteningRecovery $fixture $approved
        if ($null -eq $checkpoint) { return }
        $fixture.ShorteningCheckpoint = $checkpoint
        Write-Result 'Continuation reuses the existing accounts, profiles, fee, schedule and slots.'
        Write-Host 'Remaining writes restore and deactivate the existing schedule and perform the approved two-window concurrency check.'
        Write-Host 'The winning concurrent window will create one approved schedule and four new slots. The services generate their UUIDs.'
        if ((Read-Host 'After separate approval, type RUN REMAINING PHASE5 CHECKS to allow those writes') -cne
                'RUN REMAINING PHASE5 CHECKS') {
            Write-Result 'STOPPED: remaining schedule changes were not approved.'
            return
        }
        $fixture.ShorteningCheckpoint = Read-ShorteningCheckpoint $fixture $approved
        Assert-Passed ($fixture.ShorteningCheckpoint.Mode -ceq 'complete') 'shortening checkpoint is still complete before remaining writes'
    } else {
        Write-Result 'The full run requires a working existing ADMIN. It will create one fictional patient with a profile, two fictional doctor logins and clinical profiles, and schedule and slot fixtures for one new doctor.'
        Write-Result 'The report records fixture identifiers. Runtime grants lack DELETE, so the new records remain for separately approved cleanup.'
        $script:stage = 'fixture email availability'
        $emails = @($approved.Patient.Email, $approved.DoctorA.Email, $approved.DoctorB.Email) -join ' '
        $null = Invoke-Jdbc 'VerifyPhase5.java' "available-emails patient $emails" 'patient' 'PHASE5_DATABASE_PASSWORD'
        Write-Result 'PASS: fixture emails are unused.'
        Write-Host 'Review the exact fixture values, including the two rejection probes. No passwords are included.'
        Write-Host ($approved | ConvertTo-Json -Depth 8)
        if ((Read-Host 'Type CREATE PHASE5 FIXTURES only to approve these exact values, edits and deactivation') -cne 'CREATE PHASE5 FIXTURES') {
            Write-Result 'STOPPED: fixture approval was not given.'
            return
        }
        $fixturePasswords = Read-FixturePasswords
        if ($null -eq $fixturePasswords) {
            Write-Result "STOPPED: canceled during $stage. No services started and no fixture records were written."
            return
        }
        try {
            $admin = Start-AuthorizedServices
            $fixture = Test-Directory $admin $approved $fixturePasswords
        } finally {
            $fixturePasswords.Clear()
        }
    }
    Test-Publication $fixture $approved

    foreach ($owner in 'patient', 'doctor', 'appointment') {
        $script:stage = "verify final $owner history and runtime grants"
        $null = Invoke-Jdbc 'VerifyMySql.java' "preflight $owner" $owner 'MEDISLOT_VERIFY_PASSWORD'
        Assert-Passed ((Get-DatabaseVersion $owner) -eq $versions[$owner]) "$owner migration history, schema and exact runtime grants preserved"
    }
    Write-Result 'Scope: reservation conflict was not injected. The outage stopped Appointment Service before delivery and did not inject loss of an already committed HTTP response.'
    $script:livePassed = $true
}

$exitCode = 1
$livePassed = $false
try {
    Invoke-Phase5
    $exitCode = 0
} catch {
    $jdbcDiagnostic = Get-Phase5JdbcDiagnostic $_.Exception
    if ($jdbcDiagnostic) {
        Write-Result "FAIL: $stage. $jdbcDiagnostic"
    } elseif ($stage -eq 'credential-free preflight') {
        Write-Result "FAIL: $stage. $($_.Exception.GetBaseException().Message)"
    } else {
        Write-Result "FAIL: $stage. Raw errors and responses are withheld to protect secrets."
        if ($stage -eq 'existing admin login') { Write-Result 'An existing usable ADMIN is required. No fixture writes were attempted.' }
    }
} finally {
    foreach ($process in $processes) {
        try {
            Stop-OwnedProcess $process
            $process.WaitForExit()
        } catch { $exitCode = 1 } finally { $process.Dispose() }
    }
    foreach ($collector in $phase5Diagnostics) {
        foreach ($diagnostic in $collector.Snapshot()) { Write-Result $diagnostic }
    }
    if ($http) { $http.Dispose() }
    foreach ($password in $passwords.Values) { $password.Dispose() }
    if ($driver) {
        try { Remove-Item -LiteralPath $driver } catch { $exitCode = 1 }
    }
    try {
        Assert-Phase5PortsFree
        Write-Result 'PASS: ports 8080-8083 are free after cleanup.'
    } catch {
        $exitCode = 1
        Write-Result 'FAIL: a monitored port is occupied. Existing listeners were left alone.'
    }
    if ($livePassed -and $exitCode -eq 0) { Write-Result 'PASS: live Phase 5.1 verification completed.' }
    if ($report) { Write-Host "Sanitized report: $report" }
}
exit $exitCode
