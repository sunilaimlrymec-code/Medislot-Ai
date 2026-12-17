param([switch] $CheckExecutables)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$services = @(
    @{ Module = 'api-gateway'; Port = 8080; Owner = '' }
    @{ Module = 'patient-service'; Port = 8081; Owner = 'patient' }
    @{ Module = 'doctor-service'; Port = 8082; Owner = 'doctor' }
    @{ Module = 'appointment-service'; Port = 8083; Owner = 'appointment' }
    @{ Module = 'billing-service'; Port = 8084; Owner = 'billing' }
    @{ Module = 'mcp-server'; Port = 8085; Owner = '' }
    @{ Module = 'ai-assistant-service'; Port = 8086; Owner = '' }
)
$owners = @($services | Where-Object { $_.Owner })
$passwords = @{}
$temporaryProcesses = [System.Collections.Generic.List[System.Diagnostics.Process]]::new()
$report = Join-Path $PSScriptRoot 'phase-3.1-verification.log'
$driverPath = $null

function Write-Result([string] $message) {
    Add-Content -LiteralPath $report -Value $message -Encoding utf8
    Write-Host $message
}

function Assert-PortsFree {
    $ports = @(8080..8086)
    $listeners = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    $occupied = @($listeners | Where-Object { $ports -contains $_.Port } | Select-Object -ExpandProperty Port -Unique)
    if ($occupied.Count) {
        throw "Stop your existing services before running this script. Occupied ports: $($occupied -join ', ')."
    }
}

. (Join-Path $PSScriptRoot 'Verification.Process.ps1')

function Start-Java([string] $arguments, [string] $owner, [switch] $jdbcCheck, [string] $signingKey) {
    $info = New-ExecutableStartInfo $java $arguments
    if ($signingKey) { $info.EnvironmentVariables['JWT_SIGNING_KEY'] = $signingKey }
    $passwordVariable = ''
    if ($owner) {
        $prefix = $owner.ToUpperInvariant()
        $passwordVariable = "${prefix}_DB_PASSWORD"
        if ($jdbcCheck) {
            $passwordVariable = 'MEDISLOT_VERIFY_PASSWORD'
        } else {
            $info.EnvironmentVariables["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3306/${owner}_db?sslMode=REQUIRED"
            $info.EnvironmentVariables["${prefix}_DB_USERNAME"] = "medislot_$owner"
        }
        Set-ChildPassword $info $passwordVariable $passwords[$owner]
    }

    try {
        $process = [System.Diagnostics.Process]::Start($info)
        $temporaryProcesses.Add($process)
    } finally {
        if ($passwordVariable) { $info.EnvironmentVariables.Remove($passwordVariable) }
        if ($signingKey) { $info.EnvironmentVariables.Remove('JWT_SIGNING_KEY') }
    }

    return @{
        Process = $process
        Output = $process.StandardOutput.ReadToEndAsync()
        ErrorOutput = $process.StandardError.ReadToEndAsync()
    }
}

function Invoke-JdbcCheck([string] $mode, [string] $owner) {
    $source = Join-Path $PSScriptRoot 'VerifyMySql.java'
    $check = Start-Java "-cp `"$driverPath`" `"$source`" $mode $owner" $owner -jdbcCheck
    try {
        if (!$check.Process.WaitForExit(45000)) { throw "$owner $mode timed out." }
        # The helper emits only fixed messages, SQLState and numeric MySQL error codes.
        $output = $check.Output.GetAwaiter().GetResult().Trim()
        foreach ($line in ($output -split '\r?\n')) {
            if ($line) { Write-Result $line }
        }
        if ($check.Process.ExitCode -ne 0) { throw "$owner $mode did not pass." }
    } finally {
        Stop-OwnedProcess $check.Process
    }
}

function Test-ServiceHealth($service, [string] $signingKey) {
    $running = Start-Java "-jar `"$($service.Jar)`" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1" $service.Owner -signingKey $signingKey
    try {
        $deadline = [DateTime]::UtcNow.AddSeconds(90)
        $url = "http://127.0.0.1:$($service.Port)/actuator/health"
        do {
            if ($running.Process.HasExited) {
                throw "$($service.Module) exited before reporting healthy (exit $($running.Process.ExitCode))."
            }
            $response = @(& $curl --noproxy '*' --silent --max-time 2 --write-out '\n%{http_code}' $url)
            if ($LASTEXITCODE -eq 0 -and $response.Count -eq 2 -and
                    $response[0] -ceq '{"status":"UP"}' -and $response[1] -eq '200') {
                Write-Result "$($service.Module) port $($service.Port): HTTP 200 {""status"":""UP""}"
                return
            }
            Start-Sleep -Milliseconds 500
        } until ([DateTime]::UtcNow -ge $deadline)
        throw "$($service.Module) did not report healthy on port $($service.Port)."
    } finally {
        Stop-OwnedProcess $running.Process
    }
}

$javaHomePath = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' }
$java = Resolve-Executable 'java.exe' $javaHomePath
$curl = Resolve-Executable 'curl.exe'
$javaVersion = Get-ExecutableVersion $java '-version'
if ($javaVersion -notmatch '(?m)\bversion "25(?:[.+-]|")') {
    throw "The verifier requires Java 25. Check JAVA_HOME and PATH. Selected '$java'."
}
$curlVersion = Get-ExecutableVersion $curl '--version'
if ($curlVersion -notmatch '(?m)^curl\s') {
    throw "The selected executable did not report a curl version: '$curl'."
}
Write-Host "Java 25 launch verified: $java"
Write-Host "curl launch verified: $curl"
if ($CheckExecutables) { return }

Set-Content -LiteralPath $report -Value "Phase 3.1 verification started $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss K')" -Encoding utf8
try {
    Assert-PortsFree
    foreach ($service in $services) {
        $module = $service.Module
        $jar = Join-Path $root "$module/target/$module-1.0.0-SNAPSHOT.jar"
        if (!(Test-Path -LiteralPath $jar -PathType Leaf)) {
            throw "Missing JAR for $module. From the repository root run .\mvnw.cmd clean verify first."
        }
        $service.Jar = $jar
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [System.IO.Compression.ZipFile]::OpenRead($owners[0].Jar)
    try {
        $driver = $archive.Entries | Where-Object { $_.FullName -like 'BOOT-INF/lib/mysql-connector-j-*.jar' }
        if (@($driver).Count -ne 1) { throw 'Expected one MySQL Connector/J JAR in Patient Service.' }
        $driverPath = Join-Path ([System.IO.Path]::GetTempPath()) ("medislot-jdbc-" + [guid]::NewGuid() + ".jar")
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($driver, $driverPath)
    } finally {
        $archive.Dispose()
    }

    Write-Host 'Enter the four service passwords at the masked prompts. First, only read-only JDBC checks will run.'
    foreach ($service in $owners) {
        $owner = $service.Owner
        $passwords[$owner] = Read-Host "MySQL password for medislot_$owner" -AsSecureString
        if ($passwords[$owner].Length -eq 0) { throw "No password entered for medislot_$owner." }
        Invoke-JdbcCheck 'preflight' $owner
    }

    Write-Host 'Approval applies to startup migrations for the four MediSlot AI schemas and the rollback-only booking test.'
    $approval = Read-Host 'Type APPLY AND VERIFY to approve those database changes, or press Enter to stop'
    if ($approval -cne 'APPLY AND VERIFY') {
        Write-Result 'STOPPED: database changes were not approved. No services were started.'
        return
    }
    Write-Result 'APPROVED: Flyway startup migrations and rollback-only booking test.'
    Assert-PortsFree

    # Gateway and Patient Service need a key for startup. Keep this throwaway key isolated to their child processes.
    $bytes = New-Object byte[] 32
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($bytes)
        $verificationKey = [Convert]::ToBase64String($bytes)
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        $random.Dispose()
    }

    foreach ($service in $services) {
        $key = if ($service.Module -in @('api-gateway', 'patient-service')) { $verificationKey }
        Test-ServiceHealth $service $key
        if ($service.Owner) { Invoke-JdbcCheck 'schema' $service.Owner }
    }
    Invoke-JdbcCheck 'booking' 'appointment'
    Assert-PortsFree
    Write-Result 'PASS: all live checks completed; ports 8080-8086 are free.'
} catch {
    Write-Result "FAIL: $($_.Exception.Message)"
    throw
} finally {
    foreach ($process in $temporaryProcesses) {
        try { Stop-OwnedProcess $process } finally { $process.Dispose() }
    }
    foreach ($password in $passwords.Values) { $password.Dispose() }
    if ($driverPath) { Remove-Item -LiteralPath $driverPath -ErrorAction SilentlyContinue }
    Write-Host "Results: $report"
}
