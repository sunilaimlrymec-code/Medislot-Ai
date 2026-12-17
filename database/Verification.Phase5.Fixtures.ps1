function Assert-FixtureFields($object, [string[]] $required, [string[]] $optional = @()) {
    if ($object -isnot [PSCustomObject]) { throw 'Expected a JSON object.' }
    $names = @($object.PSObject.Properties.Name)
    foreach ($name in $required) {
        if ($name -cnotin $names) { throw "Missing fixture field: $name." }
    }
    if (@($names | Where-Object { $_ -cnotin ($required + $optional) }).Count) {
        throw 'Unexpected fixture fields. The input file must contain only the documented fields.'
    }
}

function Get-FixtureText($value, [int] $maximum) {
    if ($value -isnot [string] -or !$value.Trim() -or $value -cne $value.Trim() -or
            $value.Length -gt $maximum -or $value -match '[\x00-\x1F\x7F]') {
        throw 'Invalid fixture text.'
    }
    return $value
}

function Get-FixtureEmail($value) {
    $email = Get-FixtureText $value 254
    if ($email -cnotmatch '^[a-z0-9]+(?:[._+-][a-z0-9]+)*@example\.test$' -or $email.Split('@')[0].Length -gt 64) {
        throw 'Fixture emails must be lower-case fictional addresses at example.test.'
    }
    return $email
}

function Get-FixtureFee($value) {
    if ($value -isnot [string] -or $value -cnotmatch '^(?:0|[1-9][0-9]{0,9})\.[0-9]{2}$') {
        throw 'Specify each INR fee as a string with two decimal places.'
    }
    return [decimal]::Parse($value, [Globalization.CultureInfo]::InvariantCulture)
}

function Get-FixtureDoctor($value) {
    Assert-FixtureFields $value @('email','fullName','specialization','qualification','experienceYears','consultationFee') @('description')
    if ($value.experienceYears -isnot [int] -or $value.experienceYears -lt 0 -or $value.experienceYears -gt 100) {
        throw 'Doctor experienceYears must be an integer from 0 to 100.'
    }
    $profile = @{
        fullName = Get-FixtureText $value.fullName 150
        specialization = Get-FixtureText $value.specialization 100
        qualification = Get-FixtureText $value.qualification 150
        experienceYears = $value.experienceYears
        consultationFee = Get-FixtureFee $value.consultationFee
    }
    if ($value.PSObject.Properties['description']) { $profile.description = Get-FixtureText $value.description 4000 }
    return @{ Email = Get-FixtureEmail $value.email; Profile = $profile }
}

function Get-FixtureWindow($value, [int] $expectedMinutes) {
    Assert-FixtureFields $value @('date','startTime','endTime','timeZone','slotDurationMinutes')
    if ($value.date -isnot [string] -or $value.date -cnotmatch '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' -or
            $value.startTime -isnot [string] -or $value.startTime -cnotmatch '^(?:[01][0-9]|2[0-3]):(?:00|30)$' -or
            $value.endTime -isnot [string] -or $value.endTime -cnotmatch '^(?:[01][0-9]|2[0-3]):(?:00|30)$' -or
            $value.timeZone -isnot [string] -or $value.timeZone -cnotmatch '^[A-Za-z0-9_+./-]{1,64}$' -or
            $value.slotDurationMinutes -isnot [int] -or $value.slotDurationMinutes -ne 30) {
        throw 'Windows require an ISO date, an IANA time zone, and aligned HH:mm times with 30-minute slots.'
    }
    $culture = [Globalization.CultureInfo]::InvariantCulture
    $date = [DateTime]::ParseExact($value.date, 'yyyy-MM-dd', $culture)
    $first = [TimeSpan]::ParseExact($value.startTime, 'hh\:mm', $culture)
    $last = [TimeSpan]::ParseExact($value.endTime, 'hh\:mm', $culture)
    if ($date.Year -lt 1001 -or $date.Year -gt 9998 -or ($last - $first).TotalMinutes -ne $expectedMinutes) {
        throw 'A fixture window has the wrong date or length.'
    }
    $utc = Invoke-Jdbc 'VerifyPhase5.java' "window $($value.date) $($value.startTime) $($value.endTime) $($value.timeZone)" '' ''
    if ($utc -cnotmatch '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z \d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$') {
        throw 'Unable to validate UTC endpoints.'
    }
    $endpoints = $utc.Split(' ')
    return @{
        Request = @{ date = $value.date; startTime = $value.startTime; endTime = $value.endTime
            timeZone = $value.timeZone; slotDurationMinutes = 30 }
        Start = $endpoints[0]; End = $endpoints[1]
    }
}

function Read-FixtureFile([string] $path) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf) -or (Get-Item -LiteralPath $path).Length -gt 32768) {
        throw 'Supply a small JSON fixture file.'
    }
    $data = Get-Content -Raw -Encoding utf8 -LiteralPath $path | ConvertFrom-Json
    Assert-FixtureFields $data @('patient','doctorA','doctorB','updatedFee','initial','shortenedEndTime','concurrentA','concurrentB')
    Assert-FixtureFields $data.patient @('email','displayName')
    $patient = @{ Email = Get-FixtureEmail $data.patient.email; DisplayName = Get-FixtureText $data.patient.displayName 150 }
    $doctorA = Get-FixtureDoctor $data.doctorA
    $doctorB = Get-FixtureDoctor $data.doctorB
    if (@(@($patient.Email, $doctorA.Email, $doctorB.Email) | Sort-Object -Unique).Count -ne 3) {
        throw 'Supply three distinct fixture emails.'
    }
    if ($doctorA.Profile.fullName -eq $doctorB.Profile.fullName) {
        throw 'Supply distinct doctor names.'
    }
    $updatedFee = Get-FixtureFee $data.updatedFee
    if ($updatedFee -eq $doctorA.Profile.consultationFee) { throw 'Supply a different updated fee for Doctor A.' }
    $initial = Get-FixtureWindow $data.initial 120
    $short = [PSCustomObject]$initial.Request.Clone()
    $short.endTime = $data.shortenedEndTime
    $shortened = Get-FixtureWindow $short 90
    $concurrentA = Get-FixtureWindow $data.concurrentA 120
    $concurrentB = Get-FixtureWindow $data.concurrentB 120
    if ($concurrentA.Request.date -ne $concurrentB.Request.date -or $concurrentA.Request.date -eq $initial.Request.date -or
            $concurrentA.Request.timeZone -cne $concurrentB.Request.timeZone -or
            $concurrentA.Start -eq $concurrentB.Start -or
            [DateTimeOffset]$concurrentA.Start -ge [DateTimeOffset]$concurrentB.End -or
            [DateTimeOffset]$concurrentB.Start -ge [DateTimeOffset]$concurrentA.End -or
            ([DateTimeOffset]$concurrentA.Start -lt [DateTimeOffset]$initial.End -and
             [DateTimeOffset]$concurrentA.End -gt [DateTimeOffset]$initial.Start) -or
            ([DateTimeOffset]$concurrentB.Start -lt [DateTimeOffset]$initial.End -and
             [DateTimeOffset]$concurrentB.End -gt [DateTimeOffset]$initial.Start)) {
        throw 'Concurrency windows must overlap each other on a second date and stay separate from the initial window.'
    }
    $reversed = $initial.Request.Clone()
    $reversed.startTime = $initial.Request.endTime
    $reversed.endTime = $initial.Request.startTime
    $misaligned = $initial.Request.Clone()
    $clock = [DateTime]::ParseExact($misaligned.startTime, 'HH:mm', [Globalization.CultureInfo]::InvariantCulture)
    $misaligned.startTime = $clock.AddMinutes(1).ToString('HH:mm', [Globalization.CultureInfo]::InvariantCulture)
    return @{
        Patient = $patient; DoctorA = $doctorA; DoctorB = $doctorB; UpdatedFee = $updatedFee
        Initial = $initial; Shortened = $shortened; ConcurrentA = $concurrentA; ConcurrentB = $concurrentB
        ReversedProbe = $reversed; MisalignedProbe = $misaligned
    }
}

function Get-FixturePasswordError([int] $length, [int] $utf8Bytes, [bool] $isBlank) {
    if ($isBlank) { return 'Password cannot be blank.' }
    if ($length -lt 12) { return 'Password must contain at least 12 characters.' }
    if ($utf8Bytes -gt 72) { return 'Password cannot exceed 72 UTF-8 bytes.' }
}

function Read-FixturePassword([string] $label) {
    $script:stage = "$label password entry"
    while ($true) {
        $secret = Read-Host "$label password (minimum 12 characters, maximum 72 UTF-8 bytes; empty input cancels)" -AsSecureString
        if ($null -eq $secret) { return $null }
        try {
            if ($secret.Length -eq 0) { return $null }
            $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
            try { $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer) }
            finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer) }
            $errorMessage = Get-FixturePasswordError $value.Length ([Text.Encoding]::UTF8.GetByteCount($value)) ([string]::IsNullOrWhiteSpace($value))
            if (!$errorMessage) { return $value }
            Write-Host "$label password rejected. $errorMessage Try again or submit empty input to cancel."
        } finally {
            $value = $null
            $secret.Dispose()
        }
    }
}

function Read-FixturePasswords {
    $entered = @{}
    foreach ($label in 'New patient', 'New Doctor A', 'New Doctor B') {
        $value = Read-FixturePassword $label
        if ($null -eq $value) {
            $entered.Clear()
            return $null
        }
        $entered[$label] = $value
    }
    return $entered
}
