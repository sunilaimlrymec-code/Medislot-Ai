function Write-Result([string] $message) {
    if ($report) { Add-Content -LiteralPath $report -Value $message -Encoding utf8 }
    Write-Host $message
}

function Assert-Passed([bool] $condition, [string] $message) {
    $script:stage = $message
    if (!$condition) { throw 'Assertion failed.' }
    Write-Result "PASS: $message"
}

function Test-Packages {
    Assert-Phase5PortsFree
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    Add-Type -AssemblyName System.Net.Http
    foreach ($owner in 'gateway', 'patient', 'doctor', 'appointment') {
        $module = $modules[$owner]
        $archive = Open-Phase5Jar $module
        try {
            Assert-Phase5PackagedMigrations $archive $module
            $jars[$owner] = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
            if ($owner -eq 'patient') {
                $connectors = @($archive.Entries | Where-Object FullName -Like 'BOOT-INF/lib/mysql-connector-j-*.jar')
                if ($connectors.Count -ne 1) { throw 'Expected exactly one bundled MySQL Connector/J.' }
                $driverPath = Join-Path $root "patient-service/target/medislot-phase5-jdbc-$PID.jar"
                [IO.Compression.ZipFileExtensions]::ExtractToFile($connectors[0], $driverPath)
                $script:driver = $driverPath
            }
        } finally {
            $archive.Dispose()
        }
    }
}

function Start-OwnedJava([string] $arguments, [hashtable] $settings, [string] $owner,
                         [string] $passwordVariable, [switch] $CaptureStdout, $Diagnostics) {
    $info = New-Phase5JavaInfo $arguments
    foreach ($name in $settings.Keys) { $info.EnvironmentVariables[$name] = $settings[$name] }
    if ($passwordVariable) { Set-ChildPassword $info $passwordVariable $passwords[$owner] }
    try {
        $process = [Diagnostics.Process]::Start($info)
        $processes.Add($process)
    } finally {
        foreach ($name in $settings.Keys) { $info.EnvironmentVariables.Remove($name) }
        if ($passwordVariable) { $info.EnvironmentVariables.Remove($passwordVariable) }
    }
    if ($Diagnostics) {
        $Diagnostics.Attach($process)
    } else {
        $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        if (!$CaptureStdout) { $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null) }
    }
    return $process
}

function Start-Jdbc([string] $source, [string] $arguments, [string] $owner, [string] $passwordVariable) {
    $path = Join-Path $PSScriptRoot $source
    return (Start-OwnedJava "-cp `"$driver`" `"$path`" $arguments" @{} $owner $passwordVariable -CaptureStdout)
}

function Stop-Phase5JdbcCheck([string] $category) {
    $failure = [InvalidOperationException]::new('Phase 5 JDBC check failed.')
    $failure.Data['Phase5JdbcCategory'] = $category
    throw $failure
}

function Get-Phase5JdbcDiagnostic([Exception] $failure) {
    switch ($failure.Data['Phase5JdbcCategory']) {
        'arguments' { 'Invalid JDBC helper arguments. Check the required mode, database owner and input types.' }
        'sql' { 'MySQL login, connection or query failed.' }
        'result' { 'Unexpected JDBC query results.' }
        'timeout' { 'JDBC helper timed out.' }
        'execution' { 'JDBC helper could not complete the check.' }
    }
}

function Assert-JdbcExitCode([string] $source, [int] $code) {
    if ($code -eq 0) { return }
    if ($source -cin 'VerifyPhase5.java', 'VerifyMySql.java') {
        switch ($code) {
            2 { Stop-Phase5JdbcCheck 'arguments' }
            3 { Stop-Phase5JdbcCheck 'sql' }
            4 { Stop-Phase5JdbcCheck 'result' }
        }
    }
    Stop-Phase5JdbcCheck 'execution'
}

function Invoke-Jdbc([string] $source, [string] $arguments, [string] $owner, [string] $passwordVariable) {
    $process = Start-Jdbc $source $arguments $owner $passwordVariable
    $output = $process.StandardOutput.ReadToEndAsync()
    if (!$process.WaitForExit(45000)) { Stop-Phase5JdbcCheck 'timeout' }
    Assert-JdbcExitCode $source $process.ExitCode
    return $output.GetAwaiter().GetResult().Trim()
}

function Get-DatabaseVersion([string] $owner) {
    $directory = Join-Path $root "$($modules[$owner])/src/main/resources/db/migration"
    $result = Invoke-Jdbc 'VerifyPhase5.java' "schema $owner `"$directory`"" $owner 'PHASE5_DATABASE_PASSWORD'
    if ($result -cnotmatch '^VERSION [12]$') { Stop-Phase5JdbcCheck 'result' }
    return [int]$result.Substring(8)
}

function New-RandomSecret {
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        $random.Dispose()
    }
}

function To-Base64Url([byte[]] $bytes) {
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function New-ExpiredDoctorJwt([string] $subject, [string] $key) {
    $claims = @{
        iss = 'https://medislot.local/patient-service'; aud = @('medislot-api'); sub = $subject; role = 'DOCTOR'
        iat = [DateTimeOffset]::UtcNow.AddMinutes(-20).ToUnixTimeSeconds()
        exp = [DateTimeOffset]::UtcNow.AddMinutes(-5).ToUnixTimeSeconds()
    }
    $header = To-Base64Url ([Text.Encoding]::UTF8.GetBytes('{"alg":"HS256"}'))
    $payload = To-Base64Url ([Text.Encoding]::UTF8.GetBytes(($claims | ConvertTo-Json -Compress)))
    $message = "$header.$payload"
    $bytes = [Convert]::FromBase64String($key)
    try {
        $hmac = [Security.Cryptography.HMACSHA256]::new($bytes)
        try {
            $signature = To-Base64Url ($hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes($message)))
            return "$message.$signature"
        } finally {
            $hmac.Dispose()
        }
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
    }
}

function Read-JwtClaims([string] $token) {
    $value = $token.Split('.')[1].Replace('-', '+').Replace('_', '/')
    $value = $value.PadRight($value.Length + ((4 - $value.Length % 4) % 4), '=')
    return ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($value)) | ConvertFrom-Json)
}

function Start-Http([int] $port, [string] $method, [string] $path, [hashtable] $body, [string] $token) {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), "http://127.0.0.1:${port}$path")
    try {
        if ($body) {
            $request.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Depth 6 -Compress),
                [Text.Encoding]::UTF8, 'application/json')
        }
        if ($token) { $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $token) }
        return @{ Request = $request; Task = $http.SendAsync($request) }
    } catch {
        $request.Dispose()
        throw
    }
}

function Complete-Http($operation) {
    try {
        $response = $operation.Task.GetAwaiter().GetResult()
        try {
            return @{ Status = [int]$response.StatusCode; Body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() }
        } finally {
            $response.Dispose()
        }
    } finally {
        $operation.Request.Dispose()
    }
}

function Test-Api([string] $label, [int] $expected, [int] $port, [string] $method, [string] $path,
                  [hashtable] $body, [string] $token, [switch] $Json, [string] $ErrorCode) {
    $script:stage = $label
    $reply = Complete-Http (Start-Http $port $method $path $body $token)
    if ($reply.Status -ne $expected) {
        Write-Result "HTTP $($reply.Status) received, expected $expected."
        throw 'Unexpected HTTP status.'
    }
    if ($ErrorCode -and ($reply.Body | ConvertFrom-Json).code -cne $ErrorCode) {
        throw 'Unexpected Problem Details code.'
    }
    Write-Result "PASS: $label (HTTP $expected)"
    if ($Json) { return ($reply.Body | ConvertFrom-Json) }
}

function Read-DoctorPages([string] $token, [string] $specialization) {
    $label = 'unfiltered doctor directory'
    $query = '/api/v1/doctors?size=1'
    if ($specialization) {
        $label = "$specialization filter"
        $query += '&specialization=' + [Uri]::EscapeDataString($specialization.ToLowerInvariant())
    }
    $seen = @{}
    $total = -1
    for ($page = 0; $page -eq 0 -or $page -lt $total; $page++) {
        $result = Test-Api "$label page $page" 200 8080 'GET' "$query&page=$page" -token $token -Json
        $script:stage = "$label pagination and filter results"
        if ($page -eq 0) {
            $total = $result.totalElements
            if ($total -lt 0 -or $total -gt 10001) { throw 'Directory count exceeds the supported page range.' }
        }
        $expectedCount = if ($total -eq 0) { 0 } else { 1 }
        if ($result.page -ne $page -or $result.size -ne 1 -or $result.totalElements -ne $total -or
                @($result.items).Count -ne $expectedCount) {
            throw 'Unexpected page metadata, item count or changing directory size.'
        }
        foreach ($item in $result.items) {
            if ($item.doctorId -cnotmatch '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$' -or
                    $seen.ContainsKey($item.doctorId)) {
                throw 'Invalid or duplicate doctor ID across pages.'
            }
            if ($specialization -and $item.specialization -ine $specialization) {
                throw 'Specialization filter returned a doctor from another specialty.'
            }
            $seen.Add($item.doctorId, $item)
        }
    }
    return $seen
}

function Wait-Healthy($process, [string] $owner) {
    $script:stage = "$owner health"
    $port = $ports[$owner]
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    do {
        if ($process.HasExited) {
            Write-Result "Temporary $owner service exited with code $($process.ExitCode)."
            throw 'Service exited during startup.'
        }
        $reply = try { Complete-Http (Start-Http $port 'GET' '/actuator/health') } catch { $null }
        if ($reply -and $reply.Status -eq 200 -and ($reply.Body | ConvertFrom-Json).status -ceq 'UP') {
            Write-Result "PASS: $owner health UP on port $port"
            return
        }
        Start-Sleep -Milliseconds 400
    } until ([DateTime]::UtcNow -ge $deadline)
    throw 'Health check timed out.'
}

function Start-ServiceJar([string] $owner) {
    $script:stage = "start $owner with Flyway disabled"
    $port = $ports[$owner]
    Assert-Phase5PortsFree @($port)
    $settings = @{ SERVER_ADDRESS = '127.0.0.1' }
    $passwordVariable = ''
    if ($owner -in @('gateway', 'patient', 'doctor')) { $settings.JWT_SIGNING_KEY = $jwtKey }
    if ($owner -in @('patient', 'doctor')) { $settings.DOCTOR_IDENTITY_TOKEN = $identitySecret }
    if ($owner -in @('doctor', 'appointment')) { $settings.DOCTOR_PUBLICATION_TOKEN = $publicationSecret }
    if ($owner -eq 'gateway') {
        $settings.PATIENT_SERVICE_URL = 'http://127.0.0.1:8081'
        $settings.DOCTOR_SERVICE_URL = 'http://127.0.0.1:8082'
    }
    if ($owner -eq 'doctor') {
        $settings.PATIENT_SERVICE_URL = 'http://127.0.0.1:8081'
        $settings.APPOINTMENT_SERVICE_URL = 'http://127.0.0.1:8083'
    }
    $arguments = "-jar `"$($jars[$owner])`" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port=$port"
    if ($owner -ne 'gateway') {
        $prefix = $owner.ToUpperInvariant()
        $settings["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3306/${owner}_db?sslMode=REQUIRED"
        $settings["${prefix}_DB_USERNAME"] = "medislot_$owner"
        $passwordVariable = "${prefix}_DB_PASSWORD"
        $arguments += ' --spring.flyway.enabled=false --spring.jpa.hibernate.ddl-auto=validate --spring.sql.init.mode=never'
    }
    if ($owner -eq 'patient') { $settings.MEDISLOT_BOOTSTRAP_ADMIN_ENABLED = 'false' }
    $collector = $null
    if ($owner -in @('doctor', 'appointment') -and $null -ne (Get-Variable phase5Diagnostics -ErrorAction SilentlyContinue)) {
        if (!('Phase5PublicationDiagnostics' -as [type])) {
            Add-Type -Path (Join-Path $PSScriptRoot 'Phase5PublicationDiagnostics.cs')
        }
        $collector = [Phase5PublicationDiagnostics]::new()
        $phase5Diagnostics.Add($collector)
    }
    $service = Start-OwnedJava $arguments $settings $owner $passwordVariable -Diagnostics $collector
    Wait-Healthy $service $owner
    return $service
}

function Get-FixtureId($value, [string] $label) {
    if ($value -cnotmatch '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$') { throw 'Unexpected fixture ID.' }
    Write-Result "Fixture $label $value"
    return [string]$value
}

function Get-JdbcLines([string] $owner, [string] $arguments) {
    $result = Invoke-Jdbc 'VerifyPhase5.java' $arguments $owner 'PHASE5_DATABASE_PASSWORD'
    $id = '[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}'
    $date = '[0-9]{4}-[0-9]{2}-[0-9]{2}'
    $clock = '[0-9]{2}:[0-9]{2}:[0-9]{2}'
    $utc = "${date}T${clock}(?:\.[0-9]{1,9})?Z"
    $patterns = @{
        slots = "^SLOT $id $utc $utc (?:AVAILABLE|BLOCKED|BOOKED) [01]$"
        receipt = "^RECEIPT [0-9]+ $id [01]$"
        schedules = "^(?:SCHEDULE $id $utc $utc [01]|REVISION [0-9]+|PENDING $id $id $date $clock $clock [A-Za-z0-9_+./-]+ $utc $utc [0-9]+ [01])$"
    }
    $mode = ($arguments -split ' ', 2)[0]
    if (!$patterns.ContainsKey($mode)) { Stop-Phase5JdbcCheck 'arguments' }
    $lines = @()
    if ($result) { $lines = @($result -split '\r?\n') }
    if (@($lines | Where-Object { $_ -cnotmatch $patterns[$mode] }).Count -or
            ($mode -ceq 'receipt' -and $lines.Count -ne 1) -or
            ($mode -ceq 'schedules' -and (@($lines -cmatch '^REVISION ').Count -ne 1 -or
                @($lines -cmatch '^PENDING ').Count -gt 1))) {
        Stop-Phase5JdbcCheck 'result'
    }
    return $lines
}

function Get-PublicationReceipt([string] $doctorId) {
    $script:stage = 'read committed publication receipt'
    $rows = @(Get-JdbcLines 'appointment' "receipt appointment $doctorId")
    if ($rows.Count -ne 1) { Stop-Phase5JdbcCheck 'result' }
    $fields = $rows[0].Split(' ')
    Write-Result "Fixture doctor $doctorId $($rows[0])"
    return @{ revision = [long]$fields[1]; commandId = $fields[2]; accepted = $fields[3] -eq '1' }
}

function Get-Slots([string] $doctorId, [string] $scheduleId) {
    $script:stage = 'read committed appointment slots'
    $lines = @(Get-JdbcLines 'appointment' "slots appointment $doctorId $scheduleId")
    foreach ($line in $lines) { Write-Result "Fixture schedule $scheduleId $line" }
    return $lines
}

function Assert-SlotSequence([string[]] $rows, [string] $first, [int] $total, [int] $available) {
    $valid = $rows.Count -eq $total
    $cursor = [DateTimeOffset]::Parse($first)
    for ($i = 0; $i -lt $rows.Count; $i++) {
        $fields = $rows[$i].Split(' ')
        $status = if ($i -lt $available) { 'AVAILABLE' } else { 'BLOCKED' }
        $retired = if ($i -lt $available) { '0' } else { '1' }
        if ($fields.Count -ne 6 -or $fields[0] -cne 'SLOT' -or
                [DateTimeOffset]::Parse($fields[2]) -ne $cursor -or
                [DateTimeOffset]::Parse($fields[3]) -ne $cursor.AddMinutes(30) -or
                $fields[4] -cne $status -or $fields[5] -cne $retired) { $valid = $false }
        $cursor = $cursor.AddMinutes(30)
    }
    Assert-Passed $valid "committed UTC slot sequence ($available available of $total)"
}

function Get-DoctorState([string] $doctorId, [string] $date) {
    $script:stage = 'read committed doctor schedules by doctor UUID and ISO date'
    $state = @(Get-JdbcLines 'doctor' "schedules doctor $doctorId $date")
    foreach ($line in $state) { Write-Result "Fixture doctor $doctorId $line" }
    return $state
}

function Test-DoctorConcurrency([string] $doctorId, [string] $path, [string] $token, $firstWindow, $secondWindow) {
    $before = Get-PublicationReceipt $doctorId
    $script:stage = 'hold the fictional doctor row for concurrent overlapping HTTP requests'
    $lock = Start-Jdbc 'VerifyPhase5.java' "hold doctor $doctorId" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    $ready = $lock.StandardOutput.ReadLineAsync()
    if (!$ready.Wait(15000)) { Stop-Phase5JdbcCheck 'timeout' }
    if ($ready.GetAwaiter().GetResult() -cne 'LOCKED') {
        if ($lock.WaitForExit(1000)) { Assert-JdbcExitCode 'VerifyPhase5.java' $lock.ExitCode }
        Stop-Phase5JdbcCheck 'result'
    }
    $first = $null
    $second = $null
    try {
        $first = Start-Http 8080 'POST' $path $firstWindow.Request $token
        $second = Start-Http 8080 'POST' $path $secondWindow.Request $token
        Start-Sleep -Milliseconds 250
        $bothOutstanding = !$first.Task.IsCompleted -and !$second.Task.IsCompleted
        $a = Complete-Http $first
        $first = $null
        $b = Complete-Http $second
        $second = $null
    } finally {
        if ($first) { $first.Request.Dispose() }
        if ($second) { $second.Request.Dispose() }
        if (!$lock.WaitForExit(1000)) { Stop-OwnedProcess $lock }
    }
    $replies = @($a, $b)
    foreach ($reply in $replies | Where-Object Status -EQ 201) {
        $null = Get-FixtureId ($reply.Body | ConvertFrom-Json).scheduleId 'concurrency schedule'
    }
    $rejected = @($replies | Where-Object Status -EQ 409)
    $winner = @($replies | Where-Object Status -EQ 201)
    Assert-Passed ($bothOutstanding -and $winner.Count -eq 1 -and $rejected.Count -eq 1) 'overlapping requests spend time in flight under an InnoDB row lock and only one succeeds'
    $code = ($rejected[0].Body | ConvertFrom-Json).code
    Assert-Passed ($code -in @('PUBLICATION_PENDING', 'SCHEDULE_OVERLAP')) 'concurrent conflict uses the expected Problem Details code'
    $id = ($winner[0].Body | ConvertFrom-Json).scheduleId
    $winningWindow = if ($a.Status -eq 201) { $firstWindow } else { $secondWindow }
    $state = @(Get-DoctorState $doctorId $firstWindow.Request.date)
    $approved = @($state | Where-Object { $_ -cmatch '^SCHEDULE .* 1$' })
    $expected = "SCHEDULE $id $($winningWindow.Start) $($winningWindow.End) 1"
    Assert-Passed ($approved.Count -eq 1 -and $approved[0] -ceq $expected) 'only the winning window is committed, with the expected stored UTC endpoints'
    $script:stage = 'read committed local clock fields for the winning schedule'
    $clocks = Invoke-Jdbc 'VerifyPhase5.java' "schedule-clocks doctor $doctorId $id" 'doctor' 'PHASE5_DATABASE_PASSWORD'
    Assert-Passed ($clocks -ceq "$($winningWindow.Request.startTime):00 $($winningWindow.Request.endTime):00") 'winning schedule stores the approved local clocks in MySQL'
    $rows = @(Get-Slots $doctorId $id)
    Assert-SlotSequence $rows $winningWindow.Start 4 4
    $rangeStart = @($firstWindow.Start, $secondWindow.Start) | Sort-Object | Select-Object -First 1
    $rangeEnd = @($firstWindow.End, $secondWindow.End) | Sort-Object | Select-Object -Last 1
    $script:stage = 'count committed slots across both concurrent requests'
    $slotCount = Invoke-Jdbc 'VerifyPhase5.java' "slot-count appointment $doctorId $rangeStart $rangeEnd" 'appointment' 'PHASE5_DATABASE_PASSWORD'
    Assert-Passed ($slotCount -ceq '4') 'the losing concurrent request left no extra slots'
    $after = Get-PublicationReceipt $doctorId
    $next = $before.revision + 1
    Assert-Passed ($before.accepted -and $after.accepted -and $after.revision -eq $next -and
        $after.commandId -cne $before.commandId -and "REVISION $next" -cin $state -and
        @($state -cmatch '^PENDING ').Count -eq 0) 'concurrent winner advances both revisions once and clears pending state'
}
