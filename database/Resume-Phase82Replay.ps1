[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'Verification.Process.ps1')
$dir = Join-Path $root '.local-kafka'
$log = Join-Path $dir 'phase-8.2.log'
$java = Resolve-Executable 'java.exe' 'C:\Program Files\Java\jdk-25.0.2\bin\java.exe'
$mysql = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
$cp = Join-Path $dir 'kafka_2.13-4.4.0/libs/*'
$endpoint = '127.0.0.1:9092'
$topic = 'appointment.completed'
$id = '62e3b002-e43b-4c9a-a19a-7a76496ae1d0'
$schema = 'medislot_phase7_billing'
$user = 'medislot_p7_billing'
$uuid = 'f0805af8-f4c3-11f1-b4a4-04bf1b742e8b'
$mainUuid = '6a778e50-7a8e-11f1-9359-04bf1b742e8b'
$secrets = [Collections.Generic.List[Security.SecureString]]::new()
$sql = "SELECT bill_id, appointment_id, patient_id, doctor_id, consultation_fee, total_amount, payment_status, created_at, IFNULL(paid_at,'NULL') FROM bills WHERE appointment_id='$id';"
$password = $null
$signingKey = $null
$billing = $null
$stdout = $null
$stderr = $null

function Evidence([string] $message) {
    $line = "$(Get-Date -Format o) $message"
    Add-Content -LiteralPath $log -Value $line
    Write-Host $line
}

function Read-Sql([string] $query) {
    $connection = "--protocol=TCP --host=127.0.0.1 --port=3307 --ssl-mode=REQUIRED --user=$user --database=$schema"
    Invoke-MySqlQuery $mysql $connection $password "START TRANSACTION READ ONLY; $query COMMIT;"
}

function Read-Secret([string] $prompt) {
    $secret = Read-Host $prompt -AsSecureString
    $secrets.Add($secret)
    if (!$secret.Length) { throw 'A required masked credential was empty.' }
    return $secret
}

function Confirm-BillingIdentity {
    $expected = @($uuid,'3307',$schema,"$user@127.0.0.1") -join [char]9
    if ((Read-Sql 'SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER();') -cne $expected) {
        throw 'Unexpected isolated Billing database identity.'
    }
}

function Topic-End {
    $output = & $java -cp $cp org.apache.kafka.tools.GetOffsetShell --bootstrap-server $endpoint --topic $topic --time latest
    if ($LASTEXITCODE -or $output -notmatch '^appointment\.completed:0:([12])$') {
        throw 'Unexpected topic end offset. Replay status is ambiguous.'
    }
    [int]$Matches[1]
}

function Group-Offset {
    $output = & $java -cp $cp org.apache.kafka.tools.consumer.group.ConsumerGroupCommand --bootstrap-server $endpoint --describe --group medislot-billing
    if ($LASTEXITCODE) { throw 'Billing consumer group query failed.' }
    foreach ($line in $output) {
        if ($line -match '^\s*medislot-billing\s+appointment\.completed\s+0\s+([12])\s') {
            return [int]$Matches[1]
        }
    }
    throw 'Expected committed Billing offset was absent.'
}

function Read-Event([int] $offset) {
    $output = & $java -cp $cp org.apache.kafka.tools.consumer.ConsoleConsumer --bootstrap-server $endpoint --topic $topic --partition 0 --offset $offset --max-messages 1 --timeout-ms 12000 --formatter-property print.offset=true --formatter-property print.key=true
    $prefix = "Offset:$offset`t$id`t"
    $record = $output | Where-Object { $_.StartsWith($prefix) }
    if ($LASTEXITCODE -or !$record) { throw "Expected exact record at offset $offset could not be read." }
    $record.Substring(("Offset:$offset`t").Length)
}

try {
    $end = Topic-End
    $committed = Group-Offset
    if ($committed -gt $end) { throw 'Billing offset exceeds the topic end.' }
    Evidence "PASS: replay guard before writes. Topic end=$end and Billing committed offset=$committed."

    $password = Read-Secret 'Existing isolated Billing MySQL password'
    try { Confirm-BillingIdentity }
    catch {
        if ($_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
        Evidence "INFO: existing password rejected for $user. One masked re-entry allowed."
        $password = Read-Secret 'Re-enter existing isolated Billing MySQL password'
        try { Confirm-BillingIdentity }
        catch {
            if ($_.Exception.Message -cne 'MySQL authentication failed (error 1045).') { throw }
            Evidence "INFO: second Billing authentication failed. Offering guarded recovery for $user only."
            $rootSecret = Read-Secret 'Existing isolated MySQL root password for guarded Billing recovery'
            $password = Reset-IsolatedRuntimePassword $mysql $uuid $mainUuid @{ User=$user; Schema=$schema } $rootSecret
            if (!$password) { throw 'Billing credential recovery was declined.' }
            Confirm-BillingIdentity
            Evidence 'PASS: Billing credential recovered and authenticated against the isolated server.'
        }
    }
    $original = Read-Sql $sql
    $columns = $original -split "`t"
    if ((Read-Sql "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '1' -or
        $columns.Count -ne 9 -or $columns[0] -cne $id -or $columns[1] -cne $id -or
        $columns[4] -ne '800.00' -or $columns[5] -ne '800.00' -or
        $columns[6] -cne 'PENDING' -or $columns[8] -cne 'NULL') {
        throw 'The existing bill differs from the recorded checkpoint.'
    }
    $event = Read-Event ($end - 1)
    $snapshot = ($event -split "`t",2)[1] | ConvertFrom-Json
    if ($snapshot.patientId -cne $columns[2] -or $snapshot.doctorId -cne $columns[3] -or
        [decimal]$snapshot.consultationFee -ne 800 -or $snapshot.currency -cne 'INR') {
        throw 'Kafka event differs from the existing bill.'
    }
    Evidence "PASS: existing bill $id is unique, INR 800.00 and PENDING. Kafka event matches."

    if ($committed -lt 2 -and !(netstat -ano -p tcp | Select-String '\s127\.0\.0\.1:8084\s+\S+\s+LISTENING')) {
        $signingKey = Read-Secret 'Existing isolated JWT signing key'
        $jar = Join-Path $root 'billing-service/target/billing-service-1.0.0-SNAPSHOT.jar'
        $argsText = '-jar "{0}" --spring.config.location=classpath:/application.yml --server.address=127.0.0.1 --spring.flyway.enabled=false' -f $jar
        $info = New-ExecutableStartInfo $java $argsText
        $envVars = $info.EnvironmentVariables
        $envVars['BILLING_DB_URL'] = "jdbc:mysql://127.0.0.1:3307/${schema}?sslMode=REQUIRED"
        $envVars['BILLING_DB_USERNAME'] = $user
        $envVars['MEDISLOT_BILLING_DELIVERY_MODE'] = 'kafka'
        $envVars['SPRING_KAFKA_BOOTSTRAP_SERVERS'] = $endpoint
        Set-ChildPassword $info 'BILLING_DB_PASSWORD' $password
        Set-ChildPassword $info 'JWT_SIGNING_KEY' $signingKey
        $billing = [Diagnostics.Process]::Start($info)
        $stdout = [IO.File]::Create((Join-Path $dir "billing-replay-$($billing.Id).stdout.log"))
        $stderr = [IO.File]::Create((Join-Path $dir "billing-replay-$($billing.Id).stderr.log"))
        $outCopy = $billing.StandardOutput.BaseStream.CopyToAsync($stdout)
        $errCopy = $billing.StandardError.BaseStream.CopyToAsync($stderr)
        $deadline = [DateTime]::UtcNow.AddSeconds(70)
        $ready = $false
        do {
            if ($billing.HasExited) { throw 'Billing exited during startup. See its process logs.' }
            try { $ready = (Invoke-RestMethod 'http://127.0.0.1:8084/actuator/health' -TimeoutSec 2).status -eq 'UP' } catch { }
            if (!$ready) { Start-Sleep -Seconds 1 }
        } until ($ready -or [DateTime]::UtcNow -ge $deadline)
        if (!$ready) { throw 'Billing did not become ready.' }
    }

    if ((Topic-End) -eq 1) {
        $event | & $java -cp $cp org.apache.kafka.tools.ConsoleProducer --bootstrap-server $endpoint --topic $topic --reader-property parse.key=true --command-property acks=all
        if ($LASTEXITCODE) { throw 'Replay producer failed. Inspect offsets before any retry.' }
    } else {
        Evidence 'PASS: replay is already present. Skipped publishing a second copy.'
    }
    if ((Topic-End) -ne 2 -or (Read-Event 1) -cne $event) { throw 'Replay did not preserve the exact key and payload at offset 1.' }

    $deadline = [DateTime]::UtcNow.AddSeconds(50)
    do {
        $committed = Group-Offset
        if ($committed -eq 2) { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($committed -ne 2) { throw 'Billing did not commit the replay.' }
    if ((Read-Sql "SELECT COUNT(*) FROM bills WHERE appointment_id='$id';") -ne '1' -or
        (Read-Sql $sql) -cne $original) { throw 'Replay changed the original bill or its uniqueness.' }
    Evidence "PASS: replay at offset 1 consumed and committed (next offset 2). Exactly one unchanged INR 800.00 PENDING bill $id. Phase 8.2 essential checks passed."
} catch {
    Evidence "FAIL [Phase 8.2 replay resume] $($_.Exception.Message)"
    throw
} finally {
    if ($billing) { Stop-OwnedProcess $billing; $billing.Dispose() }
    if ($stdout) { try { $outCopy.GetAwaiter().GetResult() } finally { $stdout.Dispose() } }
    if ($stderr) { try { $errCopy.GetAwaiter().GetResult() } finally { $stderr.Dispose() } }
    foreach ($secret in $secrets) { $secret.Dispose() }
}
