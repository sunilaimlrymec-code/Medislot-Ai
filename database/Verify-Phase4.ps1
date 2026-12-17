[CmdletBinding(DefaultParameterSetName = 'Live')]
param(
    [Parameter(ParameterSetName = 'Offline')][switch] $CheckOnly,
    [Parameter(ParameterSetName = 'ReadOnly')][switch] $ReadOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

$processes = [System.Collections.Generic.List[System.Diagnostics.Process]]::new()
$driverPath = $null
$databaseSecret = $null
$http = $null
$report = $null
$stage = 'local preflight'
$passed = $false
$cleanupPassed = $true

function Write-Result([string] $message) {
    if ($report) { Add-Content -LiteralPath $report -Value $message -Encoding utf8 }
    Write-Host $message
}

function Assert-Phase4PortsFree {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    $occupied = @($listeners | Where-Object { $_.Port -in 8080, 8081 } | Select-Object -ExpandProperty Port -Unique)
    if ($occupied.Count) { throw "Occupied ports: $($occupied -join ', ')." }
}

function Start-VerificationJava([string] $arguments, [hashtable] $settings, [string] $passwordVariable) {
    $info = New-ExecutableStartInfo $java $arguments
    foreach ($name in @($info.EnvironmentVariables.Keys)) {
        if ($name -match '^(LOGGING_|MANAGEMENT_|SERVER_|PATIENT_SERVICE_URL$)') {
            $info.EnvironmentVariables.Remove($name)
        }
    }
    foreach ($name in $settings.Keys) { $info.EnvironmentVariables[$name] = $settings[$name] }
    if ($passwordVariable) { Set-ChildPassword $info $passwordVariable $databaseSecret }
    try {
        $process = [Diagnostics.Process]::Start($info)
        $processes.Add($process)
    } finally {
        foreach ($name in $settings.Keys) { $info.EnvironmentVariables.Remove($name) }
        if ($passwordVariable) { $info.EnvironmentVariables.Remove($passwordVariable) }
    }
    # Drain both pipes without retaining raw application output.
    $null = $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
    $null = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
    return $process
}

function Invoke-JdbcAssertion([string] $source, [string] $arguments, [switch] $Offline) {
    $sourcePath = Join-Path $PSScriptRoot $source
    $passwordVariable = if (!$Offline) { 'MEDISLOT_VERIFY_PASSWORD' }
    $process = Start-VerificationJava "-cp `"$driverPath`" `"$sourcePath`" $arguments" @{} $passwordVariable
    if (!$process.WaitForExit(45000)) { throw 'JDBC helper timed out.' }
    if ($process.ExitCode -ne 0) { throw 'JDBC helper failed.' }
}

function New-RandomBase64 {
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

function ConvertTo-Base64Url([byte[]] $bytes) {
    return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function New-ExpiredToken([string] $subject, [string] $key) {
    $claims = @{
        iss = 'https://medislot.local/patient-service'
        aud = @('medislot-api')
        sub = $subject
        role = 'PATIENT'
        iat = [DateTimeOffset]::UtcNow.AddMinutes(-20).ToUnixTimeSeconds()
        exp = [DateTimeOffset]::UtcNow.AddMinutes(-5).ToUnixTimeSeconds()
    }
    $header = ConvertTo-Base64Url ([Text.Encoding]::UTF8.GetBytes('{"alg":"HS256"}'))
    $payload = ConvertTo-Base64Url ([Text.Encoding]::UTF8.GetBytes(($claims | ConvertTo-Json -Compress)))
    $data = "$header.$payload"
    $keyBytes = [Convert]::FromBase64String($key)
    $hmac = [Security.Cryptography.HMACSHA256]::new($keyBytes)
    try {
        $signature = ConvertTo-Base64Url ($hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes($data)))
        return "$data.$signature"
    } finally {
        $hmac.Dispose()
        [Array]::Clear($keyBytes, 0, $keyBytes.Length)
    }
}

function Get-TokenSubject([string] $token) {
    $payload = $token.Split('.')[1].Replace('-', '+').Replace('_', '/')
    $payload = $payload.PadRight($payload.Length + ((4 - $payload.Length % 4) % 4), '=')
    $claims = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($payload)) | ConvertFrom-Json
    return $claims.sub
}

function Invoke-LocalApi([int] $port, [string] $path, [hashtable] $body, [string] $token) {
    $method = if ($body) { [Net.Http.HttpMethod]::Post } else { [Net.Http.HttpMethod]::Get }
    $request = [Net.Http.HttpRequestMessage]::new($method, "http://127.0.0.1:${port}$path")
    try {
        if ($body) {
            $request.Content = [Net.Http.StringContent]::new(
                ($body | ConvertTo-Json -Compress), [Text.Encoding]::UTF8, 'application/json')
        }
        if ($token) {
            $request.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $token)
        }
        $response = $http.SendAsync($request).GetAwaiter().GetResult()
        try {
            return @{ Status = [int] $response.StatusCode; Body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() }
        } finally {
            $response.Dispose()
        }
    } finally {
        $request.Dispose()
    }
}

function Test-Api([string] $label, [int] $expected, [int] $port, [string] $path,
                  [hashtable] $body, [string] $token, [switch] $ReturnJson, [switch] $WaitForBootstrap) {
    $script:stage = $label
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        $reply = Invoke-LocalApi $port $path $body $token
        if (!$WaitForBootstrap -or $reply.Status -ne 401) { break }
        # Health can be available while the ApplicationRunner commits the first admin.
        Start-Sleep -Milliseconds 500
    } until ([DateTime]::UtcNow -ge $deadline)
    if ($reply.Status -ne $expected) {
        Write-Result "HTTP $($reply.Status) received, expected $expected."
        throw 'Unexpected HTTP status.'
    }
    Write-Result "PASS: $label (HTTP $expected)"
    if ($ReturnJson) { return ($reply.Body | ConvertFrom-Json) }
}

function Assert-Result([bool] $condition, [string] $label) {
    $script:stage = $label
    if (!$condition) { throw 'Response assertion failed.' }
    Write-Result "PASS: $label"
}

function Start-LocalService([string] $jar, [int] $port, [hashtable] $settings, [string] $passwordVariable) {
    $arguments = "-jar `"$jar`" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port=$port"
    if ($port -eq 8081) {
        $arguments += ' --spring.flyway.enabled=false --spring.jpa.hibernate.ddl-auto=validate --spring.sql.init.mode=never'
    }
    return (Start-VerificationJava $arguments $settings $passwordVariable)
}

function Wait-Healthy($process, [int] $port) {
    $script:stage = "health on port $port"
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    do {
        if ($process.HasExited) {
            Write-Result "Temporary service exited with code $($process.ExitCode)."
            throw 'Service exited during startup.'
        }
        $reply = try { Invoke-LocalApi $port '/actuator/health' } catch { $null }
        if ($reply -and $reply.Status -eq 200 -and
                ($reply.Body | ConvertFrom-Json).status -ceq 'UP') {
            Write-Result "PASS: port $port health is UP (HTTP 200)"
            return
        }
        Start-Sleep -Milliseconds 500
    } until ([DateTime]::UtcNow -ge $deadline)
    throw 'Health check timed out.'
}

try {
    Assert-Phase4PortsFree
    $javaHomePath = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' }
    $java = Resolve-Executable 'java.exe' $javaHomePath
    if ((Get-ExecutableVersion $java '-version') -notmatch '(?m)\bversion "25(?:[.+-]|")') {
        throw 'Java 25 is required. Check JAVA_HOME and PATH.'
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    Add-Type -AssemblyName System.Net.Http
    $jars = @{}
    foreach ($module in 'patient-service', 'api-gateway') {
        $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
        if (!(Test-Path -LiteralPath $jar -PathType Leaf)) {
            throw "Missing $module JAR. Run .\mvnw.cmd clean verify first."
        }
        $jars[$module] = $jar
        $archive = [IO.Compression.ZipFile]::OpenRead($jar)
        try {
            if (!$archive.GetEntry('org/springframework/boot/loader/launch/JarLauncher.class') -or
                    !$archive.GetEntry('BOOT-INF/classes/application.yml')) {
                throw "$module is missing its Spring Boot launcher or packaged configuration."
            }
            if ($module -eq 'patient-service') {
                $driver = @($archive.Entries | Where-Object { $_.FullName -like 'BOOT-INF/lib/mysql-connector-j-*.jar' })
                if ($driver.Count -ne 1) { throw 'Expected one packaged MySQL Connector/J JAR.' }
                $driverPath = Join-Path ([IO.Path]::GetTempPath()) "medislot-phase4-$([guid]::NewGuid()).jar"
                [IO.Compression.ZipFileExtensions]::ExtractToFile($driver[0], $driverPath)
            }
        } finally {
            $archive.Dispose()
        }
    }
    Invoke-JdbcAssertion 'VerifyPhase4.java' 'check' -Offline
    $key = New-RandomBase64
    $probeId = [guid]::NewGuid().ToString()
    if ([Convert]::FromBase64String($key).Length -ne 32 -or
            (Get-TokenSubject (New-ExpiredToken $probeId $key)) -cne $probeId) {
        throw 'Temporary signing key or JWT helper self-check failed.'
    }
    Write-Result 'PASS: Java 25, executable JARs, JDBC helper, JWT helper and free ports 8080 and 8081.'
    if ($CheckOnly) { return }

    $report = Join-Path $PSScriptRoot "phase-4.1-verification-$([guid]::NewGuid().ToString('N')).log"
    Write-Result "Phase 4.1 verification started $(Get-Date -Format o)"
    Write-Result 'PASS: credential-free startup preflight'
    $stage = 'TLS JDBC login and scoped grants'
    $databaseSecret = Read-MySqlPassword 'medislot_patient'
    Invoke-JdbcAssertion 'VerifyMySql.java' 'preflight patient'
    Write-Result 'PASS: TLS JDBC login, scoped grants and cross-schema denial'
    $stage = 'applied Flyway V1 schema'
    Invoke-JdbcAssertion 'VerifyMySql.java' 'schema patient'
    Invoke-JdbcAssertion 'VerifyPhase4.java' 'history'
    Write-Result 'PASS: applied V1 history and patient table, key and index checks'
    if ($ReadOnly) {
        Write-Result 'PASS: read-only preflight completed.'
        return
    }

    $stage = 'first-admin prerequisite'
    Invoke-JdbcAssertion 'VerifyPhase4.java' 'before'
    Write-Result 'This run requires a patient_db with no ADMIN. It will create one fictional patient login and linked profile, one first-admin login and one doctor login.'
    Write-Result 'The report records the fictional emails. Scoped MySQL grants lack DELETE. Records will remain for separately approved cleanup.'
    $approval = Read-Host 'Type CREATE PHASE4 FIXTURES to approve service startup and these records, or press Enter to stop'
    if ($approval -cne 'CREATE PHASE4 FIXTURES') {
        Write-Result 'STOPPED: write approval was not given.'
        return
    }

    $stage = 'approved startup preflight'
    Assert-Phase4PortsFree
    $suffix = [guid]::NewGuid().ToString('N')
    $patient = @{ email = "phase4-patient-$suffix@example.test"; password = New-RandomBase64; displayName = 'Phase 4 Demo Patient' }
    $admin = @{ email = "phase4-admin-$suffix@example.test"; password = New-RandomBase64 }
    $doctor = @{ email = "phase4-doctor-$suffix@example.test"; password = New-RandomBase64 }
    $invalid = @{ email = "phase4-invalid-$suffix@example.test"; password = 'short'; displayName = '' }
    $privileged = foreach ($role in 'ADMIN', 'DOCTOR') {
        @{ email = "phase4-role-$role-$suffix@example.test".ToLowerInvariant()
           password = New-RandomBase64; displayName = 'Phase 4 Denied Patient'; role = $role }
    }
    $deniedDoctor = @{ email = "phase4-denied-$suffix@example.test"; password = New-RandomBase64 }
    foreach ($record in @($patient, $admin, $doctor, $invalid, $deniedDoctor) + $privileged) {
        Write-Result "Fixture identifier: $($record.email)"
    }
    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.UseProxy = $false
    $handler.AllowAutoRedirect = $false
    $http = [Net.Http.HttpClient]::new($handler)
    $http.Timeout = [TimeSpan]::FromSeconds(5)

    $patientSettings = @{
        JWT_SIGNING_KEY = $key
        PATIENT_DB_URL = 'jdbc:mysql://127.0.0.1:3306/patient_db?sslMode=REQUIRED'
        PATIENT_DB_USERNAME = 'medislot_patient'
        MEDISLOT_BOOTSTRAP_ADMIN_ENABLED = 'false'
    }
    $service = Start-LocalService $jars['patient-service'] 8081 $patientSettings 'PATIENT_DB_PASSWORD'
    Wait-Healthy $service 8081
    $stage = 'Hibernate validation and bootstrap opt-in'
    Invoke-JdbcAssertion 'VerifyPhase4.java' 'before'
    Write-Result 'PASS: Patient Service started with Hibernate validation and Flyway disabled. No admin appeared with bootstrap disabled.'
    Stop-OwnedProcess $service
    Assert-Phase4PortsFree

    $patientSettings.MEDISLOT_BOOTSTRAP_ADMIN_ENABLED = 'true'
    $patientSettings.MEDISLOT_BOOTSTRAP_ADMIN_EMAIL = $admin.email
    $patientSettings.MEDISLOT_BOOTSTRAP_ADMIN_PASSWORD = $admin.password
    try {
        $service = Start-LocalService $jars['patient-service'] 8081 $patientSettings 'PATIENT_DB_PASSWORD'
    } finally {
        $patientSettings.Remove('MEDISLOT_BOOTSTRAP_ADMIN_PASSWORD')
    }
    Wait-Healthy $service 8081
    $gateway = Start-LocalService $jars['api-gateway'] 8080 @{
        JWT_SIGNING_KEY = $key
        PATIENT_SERVICE_URL = 'http://127.0.0.1:8081'
    }
    Wait-Healthy $gateway 8080

    $registerPath = '/api/v1/auth/register'
    $loginPath = '/api/v1/auth/login'
    $profilePath = '/api/v1/patients/me'
    $doctorPath = '/api/v1/admin/doctor-accounts'
    $adminLogin = Test-Api 'bootstrapped admin login' 200 8080 $loginPath $admin -ReturnJson -WaitForBootstrap
    $profile = Test-Api 'patient registration' 201 8080 $registerPath $patient -ReturnJson
    Assert-Result ($profile.email -ceq $patient.email -and $profile.role -ceq 'PATIENT' -and
        $profile.displayName -ceq $patient.displayName) 'registration returns the fictional PATIENT profile'
    Test-Api 'duplicate registration' 409 8080 $registerPath $patient
    Test-Api 'invalid registration' 400 8080 $registerPath $invalid
    foreach ($attempt in $privileged) {
        Test-Api "public registration rejects $($attempt.role) role input" 400 8080 $registerPath $attempt
    }
    $login = Test-Api 'patient login' 200 8080 $loginPath @{ email = $patient.email; password = $patient.password } -ReturnJson
    Assert-Result ($login.tokenType -ceq 'Bearer' -and $login.expiresIn -eq 900) 'login returns a 15-minute bearer token'
    Test-Api 'invalid login' 401 8080 $loginPath @{ email = $patient.email; password = New-RandomBase64 }
    $ownProfile = Test-Api 'patient profile access' 200 8080 $profilePath -token $login.accessToken -ReturnJson
    Assert-Result ($ownProfile.userId -ceq $profile.userId -and $ownProfile.patientId -ceq $profile.patientId -and
        $ownProfile.email -ceq $patient.email) 'profile belongs to the registered patient'
    $directProfile = Test-Api 'direct Patient Service accepts a valid patient JWT' 200 8081 $profilePath -token $login.accessToken -ReturnJson
    Assert-Result ($directProfile.userId -ceq $profile.userId -and
        $directProfile.patientId -ceq $profile.patientId) 'direct Patient Service returns the same owned profile'

    $expired = New-ExpiredToken $profile.userId $key
    $signatureOffset = $login.accessToken.LastIndexOf('.') + 1
    $replacement = if ($login.accessToken[$signatureOffset] -ceq 'A') { 'B' } else { 'A' }
    $tampered = $login.accessToken.Substring(0, $signatureOffset) + $replacement +
        $login.accessToken.Substring($signatureOffset + 1)
    foreach ($port in 8080, 8081) {
        Test-Api "missing JWT on port $port" 401 $port $profilePath
        Test-Api "expired JWT on port $port" 401 $port $profilePath -token $expired
        Test-Api "tampered JWT on port $port" 401 $port $profilePath -token $tampered
        Test-Api "patient denied doctor provisioning on port $port" 403 $port $doctorPath $deniedDoctor $login.accessToken
        Test-Api "unauthenticated doctor provisioning denied on port $port" 401 $port $doctorPath $deniedDoctor
    }
    $doctorAccount = Test-Api 'admin provisions doctor login' 201 8080 $doctorPath $doctor $adminLogin.accessToken -ReturnJson
    Assert-Result ($doctorAccount.email -ceq $doctor.email -and $doctorAccount.role -ceq 'DOCTOR') 'provisioning returns a DOCTOR account'
    $doctorLogin = Test-Api 'doctor login' 200 8080 $loginPath $doctor -ReturnJson
    foreach ($port in 8080, 8081) {
        Test-Api "doctor denied patient profile on port $port" 403 $port $profilePath -token $doctorLogin.accessToken
    }

    $stage = 'database postconditions'
    $adminId = Get-TokenSubject $adminLogin.accessToken
    foreach ($id in $profile.userId, $profile.patientId, $adminId, $doctorAccount.userId) {
        if ($id -cnotmatch '^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$') { throw 'Unexpected account or profile ID.' }
    }
    $arguments = @('after', $patient.email, $profile.userId, $profile.patientId, $admin.email, $adminId,
        $doctor.email, $doctorAccount.userId, $invalid.email, $privileged[0].email, $privileged[1].email, $deniedDoctor.email)
    Invoke-JdbcAssertion 'VerifyPhase4.java' ($arguments -join ' ')
    Write-Result 'PASS: V1 history intact, first admin present, BCrypt storage and login confirmed, patient account and profile linked, and rejected requests left no extra accounts.'
    Write-Result 'Scope: committed account/profile consistency and rejected inputs checked. A profile insert failure after the account insert was not injected.'
    $passed = $true
} catch {
    if ($stage -eq 'local preflight') {
        # No credentials or tokens exist in error messages from this stage.
        Write-Result "FAIL: $stage. $($_.Exception.GetBaseException().Message)"
    } else {
        Write-Result "FAIL: $stage. Raw errors and responses are withheld to protect secrets."
        if ($stage -eq 'first-admin prerequisite') {
            Write-Result 'Check that patient_db already has V1 and contains no ADMIN. Existing accounts must be preserved.'
        }
    }
} finally {
    foreach ($process in $processes) {
        try { Stop-OwnedProcess $process } catch { $cleanupPassed = $false } finally { $process.Dispose() }
    }
    if ($http) { $http.Dispose() }
    if ($databaseSecret) { $databaseSecret.Dispose() }
    if ($driverPath) {
        try { Remove-Item -LiteralPath $driverPath } catch { $cleanupPassed = $false }
    }
    try {
        Assert-Phase4PortsFree
        Write-Result 'PASS: ports 8080 and 8081 are free after cleanup.'
    } catch {
        $cleanupPassed = $false
        Write-Result 'FAIL: port 8080 or 8081 is still occupied. Existing listeners were left alone.'
    }
    if (!$cleanupPassed) { Write-Result 'FAIL: temporary resource cleanup did not complete.' }
    if ($passed -and $cleanupPassed) { Write-Result 'PASS: live Phase 4.1 verification completed.' }
    if ($report) { Write-Host "Sanitized report: $report" }
    if (!$cleanupPassed) { exit 1 }
}
if (!$passed) { exit 1 }
