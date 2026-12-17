[CmdletBinding()]
param([switch] $CheckOnly)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
. (Join-Path $root 'database\Verification.Process.ps1')

$services = @(
    @{ Module='patient-service'; Port=8081; Prefix='PATIENT'; User='medislot_p6_patient'; Schema='medislot_phase6_patient' }
    @{ Module='doctor-service'; Port=8082; Prefix='DOCTOR'; User='medislot_p6_doctor'; Schema='medislot_phase6_doctor' }
    @{ Module='billing-service'; Port=8084; Prefix='BILLING'; User='medislot_p7_billing'; Schema='medislot_phase7_billing' }
    @{ Module='appointment-service'; Port=8083; Prefix='APPOINTMENT'; User='medislot_p6_appointment'; Schema='medislot_phase6_appointment' }
    @{ Module='mcp-server'; Port=8085; Prefix=$null }
    @{ Module='ai-assistant-service'; Port=8086; Prefix=$null }
    @{ Module='api-gateway'; Port=8080; Prefix=$null }
)
$frontend = Join-Path $root 'frontend'
$vite = Join-Path $frontend 'node_modules\vite\bin\vite.js'
$serverUuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$kafkaRoot = Join-Path $root '.local-kafka'
$kafkaDistribution = Join-Path $kafkaRoot 'kafka_2.13-4.4.0'
$kafkaLibraries = Join-Path $kafkaDistribution 'libs'
$kafkaConfiguration = Join-Path $kafkaRoot 'server.properties'
$kafkaEndpoint = '127.0.0.1:9092'

function Test-LaunchInputs {
    foreach ($service in $services) {
        $module = $service.Module
        $service.Jar = Join-Path $root "$module\target\$module-1.0.0-SNAPSHOT.jar"
        if (!(Test-Path -LiteralPath $service.Jar -PathType Leaf)) { throw "Missing $module JAR. Run .\mvnw.cmd clean verify." }
    }
    if (!(Test-Path -LiteralPath $vite -PathType Leaf) -or
        !(Test-Path -LiteralPath (Join-Path $frontend 'dist\index.html') -PathType Leaf)) {
        throw 'Run npm ci and npm run build in frontend before launch.'
    }
}

function Read-LaunchSecret([string] $label) {
    $value = Read-Host $label -AsSecureString
    $secrets.Add($value)
    if (!$value.Length) { throw "$label is required." }
    return $value
}

function Assert-LaunchPortsFree {
    $ports = @(4173) + (8080..8086)
    $occupied = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        Where-Object { $_.Port -in $ports } | Select-Object -ExpandProperty Port -Unique
    if ($occupied) {
        throw "Launch ports already in use: $($occupied -join ', '). Stop their owners before starting."
    }
}

function Clear-LauncherSecrets($info) {
    foreach ($name in 'GEMINI_API_KEY','GOOGLE_API_KEY','GOOGLE_APPLICATION_CREDENTIALS','DOCTOR_IDENTITY_TOKEN',
        'DOCTOR_PUBLICATION_TOKEN','MCP_APPOINTMENT_PROPOSAL_TOKEN','APPOINTMENT_BILLING_TOKEN','MYSQL_PWD') {
        $info.EnvironmentVariables.Remove($name)
    }
}

function Update-StartupDiagnostics($managed) {
    foreach ($output in $managed.Outputs) {
        # Drain both redirected pipes without printing raw application logs.
        for ($count = 0; $count -lt 200 -and $output.Next -and $output.Next.IsCompleted; $count++) {
            $line = $output.Next.GetAwaiter().GetResult()
            if ($null -eq $line) {
                $output.Next = $null
                break
            }
            $output.Next = $output.Reader.ReadLineAsync()
            $message = switch -Regex ($line) {
                'Access denied for user|SQLState:\s*28000' { 'MySQL rejected authentication.'; break }
                'Communications link failure|Connection refused.*3307|CJCommunicationsException' { 'MySQL connection failed. Check the isolated instance on port 3307.'; break }
                'SSLHandshakeException|SSL connection error' { 'TLS negotiation failed.'; break }
                'Schema-validation:|SchemaManagementException|FlywayValidateException' { 'Database schema or migration validation failed.'; break }
                'Port \d+ was already in use|Address already in use' { 'The bind port is in use.'; break }
                'Invalid or corrupt jarfile|Unable to access jarfile|UnsupportedClassVersionError' { 'Java or packaged JAR could not start.'; break }
                'Could not resolve placeholder|Failed to bind properties' { 'Spring could not resolve or bind application configuration.'; break }
                'WeakKeyException|JWT_SIGNING_KEY' { 'Check the shared JWT signing key configuration.'; break }
                'Bill delivery pending for appointment' { 'An appointment bill is pending Kafka delivery and will retry.'; break }
                'medislot-billing: partitions assigned:.*appointment\.completed' { 'Billing consumer assigned the appointment.completed topic.'; break }
                'failed to load config from|error when starting preview server' { 'Vite could not load its preview configuration.'; break }
                'Application run failed|APPLICATION FAILED TO START' { 'Spring Boot reported a startup failure.'; break }
                'Tomcat started on port|Netty started on port' { 'The embedded HTTP server started.'; break }
                'Started \w+Application in ' { 'Spring Boot reported application startup.'; break }
            }
            if ($message -and $managed.Diagnostics.Add($message)) {
                Write-Host "[$($managed.Label) $($output.Stream)] $message"
            }
        }
    }
}

function Start-ManagedProcess($info, [string] $label) {
    if ($stopSignal.WaitOne(0)) { throw 'Shutdown requested during startup.' }
    try { $process = [Diagnostics.Process]::Start($info) }
    catch { throw "Could not start $label using '$($info.FileName)' ($($_.Exception.GetBaseException().GetType().Name))." }
    $processes.Add($process)
    $managed = @{
        Label = $label
        Outputs = @(
            @{ Stream = 'stdout'; Reader = $process.StandardOutput; Next = $process.StandardOutput.ReadLineAsync() }
            @{ Stream = 'stderr'; Reader = $process.StandardError; Next = $process.StandardError.ReadLineAsync() }
        )
        Diagnostics = [Collections.Generic.HashSet[string]]::new()
    }
    $managedOutputs.Add($managed)
    return $process
}

function Start-LocalProcess($info, [string] $label, [string] $url, [bool] $actuator) {
    Write-Host "Starting $label. Checking $url"
    $process = Start-ManagedProcess $info $label
    $managed = $managedOutputs[$managedOutputs.Count - 1]
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    $nextProgress = [DateTime]::UtcNow.AddSeconds(10)
    $lastHealth = 'No HTTP response.'
    do {
        foreach ($item in $managedOutputs) { Update-StartupDiagnostics $item }
        if ($process.HasExited) {
            Update-StartupDiagnostics $managed
            throw "$label exited during startup with code $($process.ExitCode). $($managed.Diagnostics -join ' ')"
        }
        $ready = $false
        $reply = $null
        try {
            $reply = $healthClient.GetAsync($url).GetAwaiter().GetResult()
            $code = [int]$reply.StatusCode
            $lastHealth = "HTTP $code."
            if ($actuator) {
                try {
                    $json = $reply.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
                    if ($json.status -cin 'UP','DOWN','UNKNOWN','OUT_OF_SERVICE') {
                        $lastHealth = "HTTP $code, Actuator $($json.status)."
                        $ready = $code -eq 200 -and $json.status -ceq 'UP'
                    }
                } catch { $lastHealth = "HTTP $code with invalid Actuator JSON." }
            } else { $ready = $code -eq 200 }
        } catch { $lastHealth = 'No HTTP response (connection unavailable or timed out).' }
        finally { if ($reply) { $reply.Dispose() } }
        if ($ready) {
            Write-Host "Ready: $label at $url"
            return
        }
        if ([DateTime]::UtcNow -ge $nextProgress) {
            Write-Host "Waiting for $label. $lastHealth"
            $nextProgress = [DateTime]::UtcNow.AddSeconds(10)
        }
        if ($stopSignal.WaitOne(750)) { throw 'Shutdown requested during startup.' }
    } while ([DateTime]::UtcNow -lt $deadline)
    Update-StartupDiagnostics $managed
    throw "$label did not become ready within 90 seconds. $lastHealth $($managed.Diagnostics -join ' ')"
}

function Start-LocalKafka {
    $listener = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        Where-Object { $_.Port -eq 9092 -and $_.Address.ToString() -in '127.0.0.1','0.0.0.0' }
    if (!$listener) {
        $kafkaData = Join-Path $kafkaRoot 'data'
        if (!(Test-Path -LiteralPath (Join-Path $kafkaData 'meta.properties') -PathType Leaf)) {
            throw 'Existing Phase 8.2 Kafka metadata is missing. Restore the existing broker data before launch.'
        }
        $logConfig = Join-Path $kafkaDistribution 'config\log4j2.yaml'
        $arguments = '-Xms512m -Xmx512m "-Dkafka.logs.dir={0}" "-Dlog4j2.configurationFile={1}" -cp "{2}\*" kafka.Kafka "{3}"' -f
            $kafkaRoot,$logConfig,$kafkaLibraries,$kafkaConfiguration
        Write-Host "Starting the existing Kafka broker at $kafkaEndpoint..."
        $info = New-ExecutableStartInfo $java $arguments
        Clear-LauncherSecrets $info
        $broker = Start-ManagedProcess $info 'Kafka broker'
    } else {
        Write-Host "Checking the running Kafka broker at $kafkaEndpoint..."
    }

    $arguments = '-cp "{0}\*" org.apache.kafka.tools.TopicCommand --bootstrap-server {1} --describe --topic appointment.completed' -f
        $kafkaLibraries,$kafkaEndpoint
    $info = New-ExecutableStartInfo $java $arguments
    Clear-LauncherSecrets $info
    $probe = [Diagnostics.Process]::Start($info)
    try {
        $stdout = $probe.StandardOutput.ReadToEndAsync()
        $null = $probe.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        $deadline = [DateTime]::UtcNow.AddSeconds(40)
        while (!$probe.WaitForExit(500)) {
            foreach ($item in $managedOutputs) { Update-StartupDiagnostics $item }
            if ($stopSignal.WaitOne(0)) { throw 'Shutdown requested during Kafka startup.' }
            if (!$listener -and $broker.HasExited) { throw "Kafka broker exited with code $($broker.ExitCode). Check the Phase 8.2 Kafka logs." }
            if ([DateTime]::UtcNow -ge $deadline) { throw 'Timed out checking the Kafka appointment.completed topic.' }
        }
        if ($probe.ExitCode -ne 0 -or $stdout.GetAwaiter().GetResult() -notmatch 'Topic:\s+appointment\.completed\s+Partition:\s+\d+\s+Leader:\s+\d+\b') {
            throw 'Kafka appointment.completed has no available partition leader. Check the existing Phase 8.2 broker and topic.'
        }
        Write-Host "Ready: Kafka billing topic appointment.completed at $kafkaEndpoint."
    } finally {
        try { Stop-OwnedProcess $probe } finally { $probe.Dispose() }
    }
}

function Start-LocalService($service) {
    $argsText = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --server.port={1} --spring.flyway.enabled=false --spring.sql.init.mode=never --logging.level.root=INFO' -f $service.Jar,$service.Port
    $info = New-ExecutableStartInfo $java $argsText
    Clear-LauncherSecrets $info
    foreach ($backend in $services) {
        if ($backend.Module -eq 'api-gateway') { continue }
        if ($backend.Module -eq 'mcp-server') {
            $info.EnvironmentVariables['MCP_SERVER_URL'] = "http://127.0.0.1:$($backend.Port)/mcp"
            continue
        }
        $name = if ($backend.Module -eq 'ai-assistant-service') { 'ASSISTANT_SERVICE_URL' }
            else { $backend.Module.Replace('-','_').ToUpperInvariant() + '_URL' }
        $info.EnvironmentVariables[$name] = "http://127.0.0.1:$($backend.Port)"
    }
    $info.EnvironmentVariables['MEDISLOT_BOOTSTRAP_ADMIN_ENABLED'] = 'false'
    if ($service.Module -in 'appointment-service','billing-service') {
        $info.EnvironmentVariables['MEDISLOT_BILLING_DELIVERY_MODE'] = 'kafka'
        $info.EnvironmentVariables['SPRING_KAFKA_BOOTSTRAP_SERVERS'] = $kafkaEndpoint
    }
    if ($service.Module -eq 'appointment-service') {
        $info.EnvironmentVariables['APPOINTMENT_BILLING_DELIVERY_ENABLED'] = 'true'
    }
    Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
    if ($service.Module -in 'patient-service','doctor-service') { Set-ChildPassword $info 'DOCTOR_IDENTITY_TOKEN' $identityToken }
    if ($service.Module -in 'doctor-service','appointment-service') { Set-ChildPassword $info 'DOCTOR_PUBLICATION_TOKEN' $publicationToken }
    if ($service.Module -in 'appointment-service','mcp-server') { Set-ChildPassword $info 'MCP_APPOINTMENT_PROPOSAL_TOKEN' $proposalToken }
    if ($service.Module -eq 'ai-assistant-service') {
        Set-ChildPassword $info 'GEMINI_API_KEY' $geminiKey
        # New-ExecutableStartInfo removes all inherited MEDISLOT_* settings.
        if ($env:MEDISLOT_RAG_ENABLED -eq 'true') {
            $info.EnvironmentVariables['MEDISLOT_RAG_ENABLED'] = 'true'
            if ($env:MEDISLOT_RAG_COLLECTION) {
                $info.EnvironmentVariables['MEDISLOT_RAG_COLLECTION'] = $env:MEDISLOT_RAG_COLLECTION
            }
        }
    }
    if ($service.Prefix) {
        $prefix = $service.Prefix
        $info.EnvironmentVariables["${prefix}_DB_URL"] = "jdbc:mysql://127.0.0.1:3307/$($service.Schema)?sslMode=REQUIRED"
        $info.EnvironmentVariables["${prefix}_DB_USERNAME"] = $service.User
        Set-ChildPassword $info "${prefix}_DB_PASSWORD" $service.Secret
    }
    Start-LocalProcess $info $service.Module "http://127.0.0.1:$($service.Port)/actuator/health" $true
}

Test-LaunchInputs
if (!(Test-Path -LiteralPath $kafkaConfiguration -PathType Leaf) -or
    !(Test-Path -LiteralPath $kafkaLibraries -PathType Container)) {
    throw 'The existing Phase 8.2 Kafka distribution or server.properties is missing.'
}
$java = Resolve-Executable 'java.exe' 'C:\Program Files\Java\jdk-25.0.2\bin\java.exe'
$node = Resolve-Executable 'node.exe' 'C:\Program Files\nodejs\node.exe'
$mysql = Resolve-Executable 'mysql.exe' 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
if ($CheckOnly) {
    Write-Host 'Ready: seven packaged JARs, production frontend, Java, Node.js, MySQL client and Phase 8.2 Kafka files.'
    return
}

$processes = [Collections.Generic.List[Diagnostics.Process]]::new()
$managedOutputs = [Collections.Generic.List[hashtable]]::new()
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$created = $false
$stopSignal = [Threading.EventWaitHandle]::new($false, [Threading.EventResetMode]::ManualReset, "Local\MediSlot.Isolated3307.$sid", [ref]$created)
if (!$created) {
    $stopSignal.Dispose()
    throw 'A MediSlot launcher already owns this Windows session.'
}
try {
    Add-Type -AssemblyName System.Net.Http
    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.UseProxy = $false
    $handler.AllowAutoRedirect = $false
    # Probe loopback in this process. No PowerShell jobs or console executables per check.
    $healthClient = [Net.Http.HttpClient]::new($handler)
    $healthClient.Timeout = [TimeSpan]::FromSeconds(2)
    Assert-LaunchPortsFree
    $mysqlListener = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        Where-Object { $_.Port -eq 3307 -and $_.Address.ToString() -in '127.0.0.1','0.0.0.0' }
    if (!$mysqlListener) { throw 'Isolated MySQL is unavailable on 127.0.0.1:3307. Start the existing isolated instance before launching MediSlot.' }

    Write-Host 'Verifying scoped MySQL credentials on isolated port 3307...'
    $useCache = $env:MEDISLOT_USE_DPAPI_CACHE -ceq '1'
    foreach ($service in $services) {
        if (!$service.Prefix) { continue }
        $service.Secret = if ($useCache) {
            Read-IsolatedCredentialBlob (Get-IsolatedCredentialPath $serverUuid 3307 $service)
        } else {
            Read-VerifiedIsolatedMySqlPassword $mysql $serverUuid 3307 $service
        }
        if (!$service.Secret) { throw "No usable existing MySQL credential for $($service.Module)." }
        $secrets.Add($service.Secret)
        if ($useCache) {
            Confirm-IsolatedMySqlCredential $mysql $serverUuid 3307 $service $service.Secret
            Write-Host "[$($service.Module)] Reused verified DPAPI credential."
        }
    }
    $signingKey = Read-LaunchSecret 'Existing shared JWT signing key'
    $identityToken = Read-LaunchSecret 'Existing Doctor identity token'
    $publicationToken = Read-LaunchSecret 'Existing Doctor publication token'
    $proposalToken = Read-LaunchSecret 'Existing MCP appointment proposal token'
    $geminiKey = Read-LaunchSecret 'Existing Gemini API key'
    Assert-LaunchPortsFree
    Start-LocalKafka

    foreach ($service in $services) { Start-LocalService $service }
    $preview = New-ExecutableStartInfo $node ('"{0}" preview --host localhost --port 4173 --strictPort' -f $vite)
    Clear-LauncherSecrets $preview
    $preview.WorkingDirectory = $frontend
    Start-LocalProcess $preview 'React preview' 'http://localhost:4173/' $false
    Write-Host 'Open http://localhost:4173. Run .\Stop-MediSlot.ps1 from a second PowerShell window to shut down.'
    while (!$stopSignal.WaitOne(500)) {
        foreach ($item in $managedOutputs) { Update-StartupDiagnostics $item }
        if ($processes | Where-Object HasExited) { throw 'A managed process exited. Stopping the remaining processes.' }
    }
} finally {
    $cleanupFailed = $false
    for ($index = $processes.Count - 1; $index -ge 0; $index--) {
        $process = $processes[$index]
        try { Stop-OwnedProcess $process }
        catch { $cleanupFailed = $true; Write-Warning "Could not stop managed process $($process.Id)." }
        finally { $process.Dispose() }
    }
    foreach ($secret in $secrets) { $secret.Dispose() }
    if (Test-Path Variable:healthClient) { $healthClient.Dispose() }
    $stopSignal.Dispose()
    if ($cleanupFailed) { throw 'One or more managed processes could not be stopped.' }
    if ($processes.Count) { Write-Host 'Stopped the processes owned by this launcher.' }
}
