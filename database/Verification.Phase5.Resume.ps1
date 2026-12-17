function Read-ExistingFixtureLogin([string] $label, [string] $email, [string] $role, [string] $expectedId) {
    $script:stage = "$label existing login"
    $secret = Read-Host "$label existing password (masked)" -AsSecureString
    if ($null -eq $secret) { throw 'Existing credential entry canceled.' }
    try {
        if (!$secret.Length) { throw 'Existing credential entry canceled.' }
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
        try {
            $login = Test-Api $stage 200 8080 'POST' '/api/v1/auth/login' @{
                email = $email; password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
            } -Json
        } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
    } finally { $secret.Dispose() }
    $claims = Read-JwtClaims $login.accessToken
    Assert-Passed ($claims.role -ceq $role -and $claims.sub -ceq $expectedId) "$label has the original account UUID and role"
    return [string]$login.accessToken
}

function Assert-ExistingDoctorProfile($profile, $approvedProfile, [string] $expectedId, [decimal] $fee) {
    $expectedFee = $fee.ToString('0.00', [Globalization.CultureInfo]::InvariantCulture)
    Assert-Passed ($profile.doctorId -ceq $expectedId -and
        $profile.fullName -ceq $approvedProfile.fullName -and
        $profile.specialization -ceq $approvedProfile.specialization -and
        $profile.qualification -ceq $approvedProfile.qualification -and
        $profile.experienceYears -eq $approvedProfile.experienceYears -and
        $profile.consultationFee -ceq $expectedFee -and $profile.currency -ceq 'INR' -and
        $profile.description -ceq $approvedProfile['description']) 'existing clinical profile and approved fee match'
}

function Test-ExistingFixtures($approved) {
    $doctorId = '1835e06e-128b-4b63-b542-792666fc8115'
    $otherId = '637a4897-2c57-4cff-986a-c0d03e7e1ec4'
    $scheduleId = 'fec26c9d-6e73-4763-a8f6-630c77793089'
    $firstAccount = '7026c011-b578-4f01-8cda-d952cb20b596'
    $secondAccount = '24c4e1df-a1f4-4142-9ad4-d99df407b455'
    $patientToken = Read-ExistingFixtureLogin 'Patient' $approved.Patient.Email 'PATIENT' '098e27f4-793f-4620-9de4-a525f0e118d7'
    $doctorToken = Read-ExistingFixtureLogin 'Doctor A' $approved.DoctorA.Email 'DOCTOR' $firstAccount
    $null = Read-ExistingFixtureLogin 'Doctor B' $approved.DoctorB.Email 'DOCTOR' $secondAccount
    $patient = Test-Api 'existing patient profile' 200 8080 'GET' '/api/v1/patients/me' -token $patientToken -Json
    Assert-Passed ($patient.patientId -ceq 'a4e13022-1dd5-49e3-b766-c97cf2919ac2' -and
        $patient.userId -ceq '098e27f4-793f-4620-9de4-a525f0e118d7' -and
        $patient.email -ceq $approved.Patient.Email -and $patient.displayName -ceq $approved.Patient.DisplayName) 'existing patient profile matches the approved fixture'
    $profilePath = "/api/v1/doctors/$doctorId"
    $first = Test-Api 'existing Doctor A profile' 200 8080 'GET' $profilePath -token $patientToken -Json
    $second = Test-Api 'existing Doctor B profile' 200 8080 'GET' "/api/v1/doctors/$otherId" -token $patientToken -Json
    Assert-ExistingDoctorProfile $first $approved.DoctorA.Profile $doctorId $approved.UpdatedFee
    Assert-ExistingDoctorProfile $second $approved.DoctorB.Profile $otherId $approved.DoctorB.Profile.consultationFee
    $script:stage = 'existing clinical profile links'
    $null = Invoke-Jdbc 'VerifyPhase5.java' "links doctor $doctorId $firstAccount" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    $null = Invoke-Jdbc 'VerifyPhase5.java' "links doctor $otherId $secondAccount" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    Write-Result 'PASS: existing doctor login and profile links match.'

    return @{ DoctorId = $doctorId; SchedulePath = "$profilePath/schedule"; Token = $doctorToken; ScheduleId = $scheduleId }
}

function Get-ShorteningCheckpoint([string[]] $state, $receipt, [string] $original, [string] $shortened, [string] $pending) {
    $originalCommand = '7d95b299-4f92-4268-bb1a-800642fb8bf3'
    $shorteningCommand = 'd20966bd-e7c9-461d-a46a-73372b7ab89a'
    if (!$receipt.accepted) { return 'mismatch' }
    if ($state.Count -eq 3 -and $original -cin $state -and 'REVISION 1' -cin $state -and $pending -cin $state) {
        if ($receipt.revision -eq 1 -and $receipt.commandId -ceq $originalCommand) { return 'staged' }
        if ($receipt.revision -eq 2 -and $receipt.commandId -ceq $shorteningCommand) { return 'awaiting-doctor' }
    }
    if ($state.Count -eq 2 -and $shortened -cin $state -and 'REVISION 2' -cin $state -and
            $receipt.revision -eq 2 -and $receipt.commandId -ceq $shorteningCommand) { return 'complete' }
    return 'mismatch'
}

function Read-ShorteningCheckpoint($fixture, $approved) {
    $doctorId = $fixture.DoctorId
    $scheduleId = $fixture.ScheduleId
    $initial = $approved.Initial
    $short = $approved.Shortened
    $window = $initial.Request
    $date = $window.date
    $state = @(Get-DoctorState $doctorId $date)
    $receipt = Get-PublicationReceipt $doctorId
    $original = "SCHEDULE $scheduleId $($initial.Start) $($initial.End) 1"
    $shortened = "SCHEDULE $scheduleId $($short.Start) $($short.End) 1"
    $command = 'd20966bd-e7c9-461d-a46a-73372b7ab89a'
    $pending = "PENDING $command $scheduleId $date $($short.Request.startTime):00 $($short.Request.endTime):00 $($window.timeZone) $($short.Start) $($short.End) 30 1"
    $checkpoint = Get-ShorteningCheckpoint $state $receipt $original $shortened $pending
    Assert-Passed ($checkpoint -cne 'mismatch') 'exact known shortening command and publication checkpoint'
    $expected = if ($checkpoint -ceq 'complete') { $short } else { $initial }
    $clocks = Invoke-Jdbc 'VerifyPhase5.java' "schedule-clocks doctor $doctorId $scheduleId" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    Assert-Passed ($clocks -ceq "$($expected.Request.startTime):00 $($expected.Request.endTime):00") 'committed schedule retains its expected MySQL local clocks'
    $windows = @(Test-Api 'existing approved schedule' 200 8080 'GET' $fixture.SchedulePath -token $fixture.Token -Json)
    Assert-Passed ($windows.Count -eq 1 -and $windows[0].scheduleId -ceq $scheduleId -and $windows[0].active -and
        [TimeSpan]$windows[0].startTime -eq [TimeSpan]::Parse($expected.Request.startTime) -and
        [TimeSpan]$windows[0].endTime -eq [TimeSpan]::Parse($expected.Request.endTime) -and
        $windows[0].timeZone -ceq $window.timeZone -and $windows[0].slotDurationMinutes -eq 30 -and
        [DateTimeOffset]$windows[0].startsAt -eq [DateTimeOffset]$expected.Start -and
        [DateTimeOffset]$windows[0].endsAt -eq [DateTimeOffset]$expected.End) 'approved schedule matches the expected API and JDBC checkpoint'
    $rows = @(Get-Slots $doctorId $scheduleId)
    $available = if ($checkpoint -ceq 'staged') { 4 } else { 3 }
    Assert-SlotSequence $rows $initial.Start 4 $available
    $slotIds = @($rows | ForEach-Object { $_.Split(' ')[1] })
    Assert-Passed (($slotIds -join '|') -ceq ('c08bd07e-94dc-4f9f-85b7-ce3439d54bd4|b178624a-eff4-470c-a0ad-f22f138f301b|' +
        'd85c042c-3d6c-4bb0-9f02-5edda4e1c5ee|17aea364-3193-4e96-a157-d9b961dc9a36')) 'all four original slot UUIDs match'
    $script:stage = 'check appointment and reservation history before recovery'
    $slotHistory = Invoke-Jdbc 'VerifyPhase5.java' "slot-history appointment $doctorId $scheduleId" 'appointment' 'PHASE5_DATABASE_PASSWORD'
    Assert-Passed ($slotHistory -ceq '0') 'original slots have no appointments or reservations'
    return @{ Mode = $checkpoint; Rows = $rows; DoctorState = $state }
}

function Confirm-ShorteningRecovery($fixture, $approved) {
    $checkpoint = Read-ShorteningCheckpoint $fixture $approved
    if ($checkpoint.Mode -ceq 'complete') { return $checkpoint }
    if ((Read-Host 'After separate approval, type RETRY SAVED PHASE5 SHORTENING to retry only the existing command') -cne
            'RETRY SAVED PHASE5 SHORTENING') {
        Write-Result 'STOPPED: existing shortening retry was not approved.'
        return
    }
    $checkpoint = Read-ShorteningCheckpoint $fixture $approved
    if ($checkpoint.Mode -ceq 'complete') { return $checkpoint }
    $command = 'd20966bd-e7c9-461d-a46a-73372b7ab89a'
    $retryPath = "$($fixture.SchedulePath)/publication?expectedCommandId=$command"
    $retry = Test-Api 'reconcile the existing shortening command' 200 8080 'POST' $retryPath -token $fixture.Token -Json
    Assert-Passed ($retry.publicationStatus -ceq 'PUBLISHED' -and $retry.scheduleId -ceq $fixture.ScheduleId) 'retry acknowledges the existing schedule'
    $checkpoint = Read-ShorteningCheckpoint $fixture $approved
    Assert-Passed ($checkpoint.Mode -ceq 'complete') 'both services accepted the same revision-two command and cleared the pending state'
    return $checkpoint
}
