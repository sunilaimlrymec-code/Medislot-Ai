# Isolated Phase 5.1 MySQL scalar probe

Run from the repository root in an interactive Windows PowerShell window. Keep the same window for each step. Before starting, obtain separate approval for the server UUID MySQL automatically creates in its fresh data directory. Choose the scratch name, shared-memory channel, unused port and isolated root password yourself. The probe uses that password only on the isolated copy, with MySQL's global `super_read_only` enabled. This avoids creating another database account. TLS certificate and authentication RSA key generation are disabled. The probe uses the MySQL 8.0 native authentication handshake on loopback for this isolated instance.

## 1. Verify backup and stage only the Appointment section

```powershell
$ErrorActionPreference = 'Stop'
$repo = (Get-Location).Path
$base = 'C:\Program Files\MySQL\MySQL Server 8.0'
$server = Join-Path $base 'bin\mysqld.exe'
$client = Join-Path $base 'bin\mysql.exe'
$admin = Join-Path $base 'bin\mysqladmin.exe'
$backup = 'C:\Users\DELL\Documents\dumps\Dump20261209 (1).sql'
$hash = '2F466E7B85C60441F78FAEFA03F7165BF014E82E634ECCAD684750DA39521AE2'
if ((Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash -cne $hash) {
    throw 'Backup hash mismatch.'
}
if ((& $server --no-defaults --version) -notmatch '\b8\.0\.46\b') {
    throw 'Expected MySQL 8.0.46.'
}

function Get-Listeners {
    [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
}
$port = [int](Read-Host 'Unused isolated loopback port above 1023, excluding 3306 and 33060')
if ($port -lt 1024 -or $port -gt 65535 -or $port -in 3306,33060 -or
        @(Get-Listeners | Where-Object Port -eq $port).Count) { throw 'Choose a different port.' }
$channel = Read-Host 'Your chosen unused shared-memory channel and scratch folder name'
if ($channel -cnotmatch '^[A-Za-z][A-Za-z0-9_-]{7,47}$') { throw 'Invalid channel name.' }
$originalPids = @(Get-Process mysqld -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Id)
$originalListeners = @(Get-Listeners | Where-Object Port -in 3306,33060 | ForEach-Object ToString)
$scratch = Join-Path $env:LOCALAPPDATA $channel
if (Test-Path -LiteralPath $scratch) { throw 'Use a new scratch folder.' }
New-Item -ItemType Directory -Path $scratch | Out-Null
$dataDir = Join-Path $scratch 'data'
$appointmentDump = Join-Path $scratch 'appointment-only.sql'
$dump = [IO.File]::ReadAllText($backup)
$doctorMarker = $dump.IndexOf('CREATE DATABASE  IF NOT EXISTS `doctor_db`', [StringComparison]::Ordinal)
if ($doctorMarker -lt 0) { throw 'Expected the inspected Doctor section after Appointment.' }
$section = $dump.Substring(0, $doctorMarker)
$tables = @([regex]::Matches($section, '(?m)^CREATE TABLE `([a-z_]+)`') |
    ForEach-Object { $_.Groups[1].Value })
if (($tables -join '|') -cne 'appointment_slots|appointments|doctor_slot_publications|flyway_schema_history' -or
        @([regex]::Matches($section, '(?m)^USE ')).Count -ne 1 -or
        $section -cnotmatch '(?m)^USE `appointment_db`;' -or
        $section -cnotmatch 'V2__track_schedule_publication\.sql' -or
        $section -cnotmatch '17aea364-3193-4e96-a157-d9b961dc9a36') {
    throw 'The Appointment tables, V2 history or original slot are missing.'
}
[IO.File]::WriteAllText($appointmentDump, $section, [Text.UTF8Encoding]::new($false))
Remove-Variable dump,section
```

## 2. Set the isolated password with TCP disabled

```powershell
$crypto = @('--skip-ssl', '--skip-auto-generate-certs',
    '--skip-caching-sha2-password-auto-generate-rsa-keys', '--skip-sha256-password-auto-generate-rsa-keys',
    '--default-authentication-plugin=mysql_native_password')
& $server --no-defaults --initialize-insecure "--basedir=$base" "--datadir=$dataDir" @crypto
if ($LASTEXITCODE -ne 0) { throw 'Isolated initialization failed.' }

$common = @('--no-defaults', ('--basedir="{0}"' -f $base), ('--datadir="{0}"' -f $dataDir),
    '--mysqlx=OFF', '--skip-log-bin', '--event-scheduler=OFF', '--local-infile=OFF',
    '--shared-memory', "--shared-memory-base-name=$channel") + $crypto
$memory = @('--no-defaults', '--no-login-paths', '--protocol=MEMORY',
    "--shared-memory-base-name=$channel", '--host=localhost', '--user=root')
$owned = Start-Process $server -ArgumentList ($common + '--skip-networking') -WindowStyle Hidden -PassThru
# Wait for startup, then run the target check. If it fails, stop and investigate.
$target = & $client @memory --skip-password -N -B -e 'SELECT @@datadir, @@shared_memory_base_name, @@skip_networking'
if ($LASTEXITCODE -ne 0 -or $owned.HasExited) { throw 'Isolated startup check failed.' }
$parts = ([string]$target).Split([char]9)
if ($parts.Count -ne 3 -or $parts[0].Replace('/','\').TrimEnd('\') -ne $dataDir -or
        $parts[1] -cne $channel -or $parts[2] -ne '1') { throw 'Unexpected isolated target.' }

# Enter your chosen new isolated password twice at mysqladmin's masked prompts.
& $admin @memory --skip-password password
if ($LASTEXITCODE -ne 0) { throw 'Isolated password setup failed.' }
$plugin = & $client @memory --password -N -B -e 'SELECT plugin FROM mysql.user WHERE User = ''root'' AND Host = ''localhost'''
if ($LASTEXITCODE -ne 0 -or $plugin -cne 'mysql_native_password') {
    throw 'Unexpected isolated authentication plugin. Stop before enabling TCP.'
}
& $admin @memory --password shutdown
if ($LASTEXITCODE -ne 0 -or !$owned.WaitForExit(30000)) { throw 'Isolated shutdown did not complete.' }
```

## 3. Restore and lock the loopback target read-only

```powershell
if (@(Get-Listeners | Where-Object Port -eq $port).Count) { throw 'Isolated port is occupied.' }
$owned = Start-Process $server -ArgumentList ($common + @("--port=$port", '--bind-address=127.0.0.1')) -WindowStyle Hidden -PassThru
$tcp = @('--no-defaults', '--no-login-paths', '--protocol=TCP', '--host=127.0.0.1',
    "--port=$port", '--user=root', '--password', '--ssl-mode=DISABLED')
# Wait for startup, then verify the isolated target again using the masked password prompt.
$target = & $client @tcp -N -B -e 'SELECT @@datadir, @@shared_memory_base_name, @@port, @@bind_address, @@version'
if ($LASTEXITCODE -ne 0 -or $owned.HasExited) { throw 'TCP target check failed.' }
$parts = ([string]$target).Split([char]9)
if ($parts.Count -ne 5 -or $parts[0].Replace('/','\').TrimEnd('\') -ne $dataDir -or
        $parts[1] -cne $channel -or [int]$parts[2] -ne $port -or $parts[3] -ne '127.0.0.1' -or
        $parts[4] -ne '8.0.46') { throw 'Unexpected TCP target. Do not import.' }

# At the MySQL prompt, enter the two commands below, substituting the printed path in SOURCE.
$appointmentDump.Replace('\','/')
& $client @tcp --local-infile=0 --show-warnings
```

```sql
SOURCE C:/paste/the/printed/appointment-only.sql
SHOW DATABASES;
SELECT version, script, success FROM appointment_db.flyway_schema_history ORDER BY installed_rank;
SELECT COUNT(*) AS original_slot
FROM appointment_db.appointment_slots
WHERE slot_id = '17aea364-3193-4e96-a157-d9b961dc9a36';
SET GLOBAL super_read_only = ON;
SELECT @@super_read_only;
EXIT
```

Stop if the import reports any error. Expect only `appointment_db` and MySQL system schemas, two successful Flyway rows ending at V2, original slot count 1, and `super_read_only = 1`.

## 4. Run the probe and stop the isolated instance

```powershell
$jar = (Resolve-Path (Join-Path $repo 'appointment-service/target/appointment-service-1.0.0-SNAPSHOT.jar')).Path
$probeDir = Join-Path $repo 'appointment-service/target/phase5-exists-probe'
$null = New-Item -ItemType Directory -Path $probeDir -Force
Push-Location $probeDir
try {
    jar xf $jar BOOT-INF/lib BOOT-INF/classes
    if ($LASTEXITCODE -ne 0) { throw 'Packaged dependency extraction failed.' }
    $cp = "$probeDir;$probeDir/BOOT-INF/classes;$probeDir/BOOT-INF/lib/*"
    javac -cp "$cp" -d "$probeDir" (Join-Path $repo 'database/ProbePhase5Exists.java')
    if ($LASTEXITCODE -ne 0) { throw 'Probe compilation failed.' }
    java -cp "$cp" ProbePhase5Exists $port "$dataDir"
    if ($LASTEXITCODE -ne 0) { throw 'Probe setup or JDBC failed. Save the sanitized output.' }
} finally {
    Pop-Location
}
```

The probe prints the Java types and fixed exception class names for both queries. Save those lines, including any conversion failure. Run the shutdown checks even if the probe fails, after confirming the current target matches Step 3.

```powershell
& $admin @tcp shutdown
if ($LASTEXITCODE -ne 0 -or !$owned.WaitForExit(30000)) { throw 'Isolated shutdown did not complete.' }
if (@(Get-Listeners | Where-Object Port -eq $port).Count) { throw 'Isolated port still has a listener.' }
$currentPids = @(Get-Process mysqld -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Id)
$currentListeners = @(Get-Listeners | Where-Object Port -in 3306,33060 | ForEach-Object ToString)
if (@($originalPids | Where-Object { $_ -notin $currentPids }).Count -or
        @($originalListeners | Where-Object { $_ -notin $currentListeners }).Count) {
    throw 'An original MySQL process or listener changed during the rehearsal.'
}
Write-Host 'Isolated instance stopped. Original MySQL processes and listeners are still present.'
```

If startup or authentication fails before the target can be verified, use the recorded `$owned` process handle to identify the isolated process. Avoid issuing shutdown against an unverified endpoint. Retain the scratch copy and existing backups.
