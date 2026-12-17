# Phase 5.1 local verification

Preparation can run without credentials. Live migration, fixture creation and cleanup each require separate explicit approval. The two launchers use the packaged MySQL and Flyway libraries from the Phase 5 JARs. The migration launcher starts no microservice. The verification launcher never runs Flyway.

## Final live result

Phase 5.1 is complete. The final Maven `clean verify` on December 10, 2026 passed all seven service modules with **56 tests, zero failures, zero errors, and zero skips**.

The operator-run report `database/phase-5.1-verification-81b04af2c53e476eb59fa18c8c65dcf6.log` recorded **82 PASS entries and zero FAIL entries**. The post-fix read-only probe returned `java.lang.Long 0` from both Spring Data existence methods without conversion errors.

| Revision | Verified outcome |
| --- | --- |
| 2 | The guarded retry accepted the saved shortening command. The schedule ended at 10:30 Asia/Kolkata and 05:00 UTC. Three slots remained available and the final original slot became blocked and retired. |
| 3 | With Appointment unavailable, restoration returned HTTP 202 and left the approved window and slots intact. After restart, retry accepted the same restoration command and made all four original slot UUIDs available again. |
| 4 | Soft deactivation kept the schedule row and all four original slot UUIDs. All four slots were blocked and retired. |
| 5 | Exactly one concurrent overlapping request succeeded. The winner stored 10:00 to 12:00 Asia/Kolkata and 04:30 to 06:30 UTC on 2026-12-27, with four available slots and no extra slots from the loser. |

Doctor and Appointment both finished at revision 5 with no pending publication. Health, TLS JDBC, Hibernate schema validation, exact runtime grants, and cross-schema denials passed. Patient remained at V1 and Doctor and Appointment remained at V2. The report confirmed temporary process cleanup and free ports 8080 to 8083. Its connection-failure diagnostic belongs to the deliberate outage before delivery. No committed-response-loss fault was injected.

## Credential-free checks

Run from the repository root in Windows PowerShell. Build the JARs first if they are missing or stale.

```powershell
.\mvnw.cmd clean verify
powershell.exe -NoProfile -File .\database\Verify-Phase5.ps1 -CheckOnly
powershell.exe -NoProfile -File .\database\Apply-Phase5Migration.ps1 -Owner doctor -CheckOnly
powershell.exe -NoProfile -File .\database\Apply-Phase5Migration.ps1 -Owner appointment -CheckOnly
```

The offline checks passed for Java 25, the four JARs, packaged SQL matching source, both migration launchers, the JDBC and JWT helpers, and free ports 8080–8083. The full Maven `clean verify` regression passed all 50 tests. All four V1 files matched their recorded pre-Phase 5 SHA-256 hashes. Live database checks and service startup remain pending.

## V2 changes

| Schema and table | Change |
| --- | --- |
| `doctor_db.doctors` | Adds required `schedule_revision BIGINT DEFAULT 0` for the last completed publication decision. |
| `doctor_db.doctor_schedules` | Adds required `active BOOLEAN DEFAULT TRUE` for deactivation and `time_zone VARCHAR(64) DEFAULT 'UTC'`. Adds `starts_at` and `ends_at` as `DATETIME(6)`. V2 initially permits NULL for the endpoints, backfills them from the V1 local date and times interpreted as UTC, then makes them required. Adds a nonunique overlap index on `(doctor_id, active, starts_at)`. |
| `doctor_db.pending_schedule_changes` | Creates an InnoDB utf8mb4 table with one row per doctor. Its `doctor_id` is both the primary key and a local foreign key to `doctors`. A nullable `command_id` marks whether a publication is pending. Required fields store the schedule UUID, local date, local start/end times, unsigned slot duration, active flag, time zone and UTC start/end. This lets the service retain pending work without DELETE privileges. |
| `appointment_db.appointment_slots` | Adds required `schedule_retired BOOLEAN DEFAULT FALSE`. This distinguishes slots retired by scheduling from other blocked slots. |
| `appointment_db.doctor_slot_publications` | Creates an InnoDB utf8mb4 table keyed by the scalar doctor UUID, with required `revision BIGINT DEFAULT 0`, a nullable command UUID and required `accepted BOOLEAN DEFAULT FALSE`. It records the latest decision for replay. There is no cross-schema foreign key. |

Before migrating, inspect any V1 schedule rows. V1 stores no time zone. If their original times should be interpreted in another zone, pause and resolve the data conversion before approving V2.

## December 9 backup inspection and isolated restore rehearsal

Offline inspection of `C:\Users\DELL\Documents\dumps\Dump20261209.sql` confirmed **22,548 bytes**, four schema sections with completion markers, and all 11 expected InnoDB tables. The seven application definitions match V1 after normalizing MySQL's dump formatting, including defaults, indexes, local foreign keys, checks and the stored generated reservation key. Each Flyway history contains one successful V1 row with the expected filename and checksum. The dump contains three user rows and one linked patient row. The other application tables have no INSERT rows. The inspection did not display account values.

| Schema | Tables | Application rows | Flyway V1 checksum |
| --- | ---: | ---: | ---: |
| `patient_db` | 3 | 4 | `-270346530` |
| `doctor_db` | 3 | 0 | `1064673414` |
| `appointment_db` | 3 | 0 | `697731824` |
| `billing_db` | 2 | 0 | `-1131614169` |

The dump contains no views, routines, events, or triggers. The V1 files require none, and the source trigger query returned zero rows. If you need to establish that the live source has no ad hoc objects, use Workbench with a maintenance connection that can see their metadata:

```sql
SELECT 'views' AS object_type, COUNT(*) AS object_count FROM information_schema.views
WHERE table_schema IN ('patient_db','doctor_db','appointment_db','billing_db')
UNION ALL
SELECT 'routines', COUNT(*) FROM information_schema.routines
WHERE routine_schema IN ('patient_db','doctor_db','appointment_db','billing_db')
UNION ALL
SELECT 'events', COUNT(*) FROM information_schema.events
WHERE event_schema IN ('patient_db','doctor_db','appointment_db','billing_db');
```

This is an application-schema backup. MySQL login accounts, grants and server settings are outside it. If rebuilding a host, use the scoped provisioning steps and securely re-inject service credentials. The dump itself contains application password hashes and should stay in restricted storage. [Scoped MySQL account setup](README.md#2-create-one-account-per-service)

### Windows restore commands after explicit approval

**Rehearsal result.** The approved restore passed on December 9, 2026. The backup's SHA-256 matched after correcting a transcription error in the command above the import. MySQL 8.0.46 ran as PID 8556 using the unique shared-memory channel `MediSlotRehearsal_8025f149415848658544a7fca4ebf2e7` and a fresh private data directory under that name in `%LOCALAPPDATA%`. The target check confirmed the expected directory and channel and that TCP was disabled before import. The restored copy had 11 InnoDB tables, 33 indexes with the expected names and ordered columns, 11 primary keys, seven secondary unique constraints, three foreign keys, eight checks, and the stored generated reservation key. Application row counts and all four successful V1 histories matched the table above, with zero orphan patient profiles.

Only PID 8556 was shut down. The original MySQL process IDs, 5696 and 7008, were present before and after. The rehearsal commands connected exclusively to the isolated shared-memory target. The scratch directory is retained pending cleanup approval. No V2 migration ran.

Run these steps in a dedicated Windows PowerShell window on a private Windows host or disposable Windows VM after you approve the rehearsal. Use the installed MySQL 8.0.46 binaries. The dump contains its original `USE` statements and `DROP TABLE IF EXISTS` commands, so restore it only into a newly initialized data directory. The temporary instance uses a unique local shared-memory channel, with TCP and the X Plugin disabled. It uses an empty-password root only inside this rehearsal instance. [MySQL Windows instance setup](https://dev.mysql.com/doc/refman/8.0/en/multiple-windows-command-line-servers.html) [MySQL shared-memory transport](https://dev.mysql.com/doc/refman/8.0/en/connection-options.html)

1. Verify the exact backup, initialize the isolated instance and prove the client reached the right data directory. The commands do not install a service.

   ```powershell
   $backup = 'C:\Users\DELL\Documents\dumps\Dump20261209.sql'
   $expectedHash = '5DB7B8441D809945A7FD0EF721F01ABE8E6AB1A6A83DFCD157F663A3C63AA800'
   if ((Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash -ne $expectedHash) {
       throw 'The backup differs from the inspected file.'
   }
   $base = 'C:\Program Files\MySQL\MySQL Server 8.0'
   $channel = "MediSlotRehearsal_$([guid]::NewGuid().ToString('N'))"
   $scratch = Join-Path $env:LOCALAPPDATA $channel
   if (Test-Path -LiteralPath $scratch) { throw 'Expected a new private scratch path.' }
   $null = New-Item -ItemType Directory -Path $scratch -ErrorAction Stop
   $dataDir = Join-Path $scratch 'data'
   $server = Join-Path $base 'bin\mysqld.exe'
   $client = Join-Path $base 'bin\mysql.exe'
   $admin = Join-Path $base 'bin\mysqladmin.exe'

   & $server --no-defaults --initialize-insecure "--basedir=$base" "--datadir=$dataDir"
   if ($LASTEXITCODE -ne 0) { throw 'Rehearsal initialization failed.' }
   $serverArgs = @('--no-defaults', ('--basedir="{0}"' -f $base), ('--datadir="{0}"' -f $dataDir),
       '--skip-networking', '--mysqlx=OFF', '--skip-log-bin', '--shared-memory',
       "--shared-memory-base-name=$channel")
   $rehearsal = Start-Process -FilePath $server -ArgumentList $serverArgs -WindowStyle Hidden -PassThru
   $connection = @('--no-defaults', '--protocol=MEMORY', "--shared-memory-base-name=$channel",
       '--user=root', '--skip-password', '--host=localhost')
   $rehearsalTargetVerified = $false
   for ($attempt = 0; $attempt -lt 30; $attempt++) {
       if ($rehearsal.HasExited) { break }
       $probe = & $client @connection --batch --skip-column-names --raw --execute='SELECT @@skip_networking, @@shared_memory_base_name, @@datadir' 2>$null
       if ($LASTEXITCODE -eq 0) {
           $values = ([string]$probe).Split([char]9)
           if ($values.Count -ne 3 -or $values[0] -ne '1' -or $values[1] -cne $channel -or
                   $values[2].Replace('/', '\').TrimEnd('\') -ne $dataDir.TrimEnd('\')) {
               throw 'Unexpected MySQL target. Stop without importing.'
           }
           $rehearsalTargetVerified = $true
           break
       }
       Start-Sleep -Seconds 1
   }
   if (!$rehearsalTargetVerified) { throw 'The isolated MySQL instance did not become ready.' }
   ```

2. Stream the exact dump to the verified rehearsal connection. The client exit code reports failure without displaying raw SQL or data.

   ```powershell
   if (!$rehearsalTargetVerified -or $rehearsal.HasExited) { throw 'Verify the rehearsal target first.' }
   $info = [Diagnostics.ProcessStartInfo]::new()
   $info.FileName = $client
   $info.Arguments = ($connection + @('--binary-mode', '--local-infile=0')) -join ' '
   $info.UseShellExecute = $false
   $info.RedirectStandardInput = $true
   $info.RedirectStandardOutput = $true
   $info.RedirectStandardError = $true
   $info.CreateNoWindow = $true
   $restore = [Diagnostics.Process]::Start($info)
   $null = $restore.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null)
   $null = $restore.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
   try {
       $inputFile = [IO.File]::OpenRead($backup)
       try { $inputFile.CopyTo($restore.StandardInput.BaseStream) }
       finally { $inputFile.Dispose(); $restore.StandardInput.Close() }
       $restore.WaitForExit()
       if ($restore.ExitCode -ne 0) { throw 'Rehearsal import failed. Do not proceed to V2.' }
   } finally {
       $restore.Dispose()
   }
   ```

3. Check exact table and row counts, constraints, referential integrity, and all four histories on that same connection. Expect 11 InnoDB tables, 11 primary keys, seven secondary unique constraints, three foreign keys, eight checks, zero orphan profiles and the counts and checksums listed above.

   ```powershell
   if (!$rehearsalTargetVerified -or $rehearsal.HasExited) { throw 'Verify the rehearsal target first.' }
   $checkSql = @'
   SELECT COUNT(*) AS innodb_tables FROM information_schema.tables
   WHERE table_schema IN ('patient_db','doctor_db','appointment_db','billing_db') AND engine='InnoDB';
   SELECT constraint_type, COUNT(*) AS constraints_found FROM information_schema.table_constraints
   WHERE constraint_schema IN ('patient_db','doctor_db','appointment_db','billing_db')
   GROUP BY constraint_type ORDER BY constraint_type;
   SELECT 'users' AS table_name, COUNT(*) AS row_count FROM patient_db.users
   UNION ALL SELECT 'patients', COUNT(*) FROM patient_db.patients
   UNION ALL SELECT 'doctors', COUNT(*) FROM doctor_db.doctors
   UNION ALL SELECT 'doctor_schedules', COUNT(*) FROM doctor_db.doctor_schedules
   UNION ALL SELECT 'appointment_slots', COUNT(*) FROM appointment_db.appointment_slots
   UNION ALL SELECT 'appointments', COUNT(*) FROM appointment_db.appointments
   UNION ALL SELECT 'bills', COUNT(*) FROM billing_db.bills;
   SELECT COUNT(*) AS orphan_profiles FROM patient_db.patients p
   LEFT JOIN patient_db.users u ON u.user_id=p.user_id WHERE u.user_id IS NULL;
   SELECT 'patient_db' AS schema_name, version, script, checksum, success FROM patient_db.flyway_schema_history
   UNION ALL SELECT 'doctor_db', version, script, checksum, success FROM doctor_db.flyway_schema_history
   UNION ALL SELECT 'appointment_db', version, script, checksum, success FROM appointment_db.flyway_schema_history
   UNION ALL SELECT 'billing_db', version, script, checksum, success FROM billing_db.flyway_schema_history;
   '@
   & $client @connection --table "--execute=$checkSql"
   if ($LASTEXITCODE -ne 0) { throw 'Rehearsal validation query failed.' }
   ```

4. Shut down only the rehearsal instance. If target verification failed and the process is still running, stop the saved rehearsal process by its specific process object. Retain the protected scratch directory until cleanup is approved.

   ```powershell
   if ($rehearsalTargetVerified -and !$rehearsal.HasExited) {
       & $admin @connection shutdown
       if ($LASTEXITCODE -ne 0 -or !$rehearsal.WaitForExit(15000)) {
           throw 'Rehearsal shutdown did not complete.'
       }
   } elseif (!$rehearsal.HasExited) {
       Stop-Process -InputObject $rehearsal
   }
   ```

## Migration runbook

**Migration results.** The isolated rehearsal passed. The pre-migration report `phase-5.1-verification-c8a0f89e8bfa4e28a0934d9e9d9075d9.log` confirms clean V1 for Patient, Doctor and Appointment. The post-migration report `phase-5.1-verification-5f33d6c7d2bb4d6295bfa641bca98e3a.log` confirms Patient remained V1 and both Doctor and Appointment reached clean V2. The three TLS JDBC, runtime grant, cross-schema denial, and schema/history checks passed. Ports 8080–8083 were free afterward. The operator reported a successful post-migration Maven `clean verify` across all seven services with 50 tests and zero failures, errors or skips.

**Billing baseline comparison passed.** The two post-migration Workbench `SHOW CREATE TABLE` definitions match the verified pre-migration dump. The comparison covered columns, data types, nullability, defaults, primary keys, unique constraints, indexes and their column order, check constraints, InnoDB, and `utf8mb4_0900_ai_ci`. Workbench confirmed zero bills, exactly one successful V1 history row with script `V1__create_bills.sql` and checksum `-1131614169`, and the documented Billing runtime grants. The live definitions and values came from the operator's read-only Workbench checks.

The pre-migration Maven `clean verify` run passed all 50 tests with zero failures, errors or skips. Credential-free checks of both migration launchers passed against the rebuilt JARs. No Java processes or listeners on ports 8080–8086 remained after those checks.

1. Stop the MediSlot services and other writers. Use the dedicated local databases. Confirm the clean V1 histories and runtime grants with the read-only check below. It also accepts clean V2 if migrations have already run. It rejects a failed history row, a checksum mismatch or V2 objects without V2 history.

   ```powershell
   powershell.exe -NoProfile -File .\database\Verify-Phase5.ps1 -ReadOnly
   ```

2. In MySQL Workbench, use an authorized maintenance connection and **Server → Data Export**. Export structure and data for `doctor_db` and `appointment_db`, including each `flyway_schema_history`. Include creation statements and take the backups while writers are stopped. Store dumps outside the repository with restricted access and verify they restore in a disposable MySQL instance before the live migration. Back up `patient_db` separately before the later fixture run if you need a pre-fixture restore point.
3. After separate migration approval, use an existing authorized migration connection that can read schema metadata and perform the scoped DDL, backfill and Flyway history writes. The runtime accounts keep their existing grants. The launcher rejects runtime usernames, confirms the target is at clean V1, applies only V2, and checks the resulting V2 schema and history. Run one owner at a time.

   ```powershell
   powershell.exe -NoProfile -File .\database\Apply-Phase5Migration.ps1 -Owner doctor
   powershell.exe -NoProfile -File .\database\Apply-Phase5Migration.ps1 -Owner appointment
   ```

   Type `APPLY DOCTOR V2` or `APPLY APPOINTMENT V2` at the corresponding prompt only after approval and backup. Enter the migration password at the masked prompt. Stop after the first failure. After both succeed, rerun `Verify-Phase5.ps1 -ReadOnly` with the three runtime accounts. Patient should report V1, and Doctor and Appointment should report V2.

   Run the launchers separately. Proceed to Appointment only when the Doctor launcher explicitly prints that V2 was applied and the Flyway history and schema checks passed. A canceled prompt can exit successfully without applying anything.

4. Before Doctor V2 and after Appointment V2, run this read-only comparison in Workbench connected as `medislot_billing`. Keep the output local. Expect one successful V1 entry with checksum `-1131614169`, unchanged bill count and unchanged scoped grants.

   ```sql
   SHOW GRANTS;
   SHOW CREATE TABLE billing_db.bills;
   SHOW CREATE TABLE billing_db.flyway_schema_history;
   SELECT version, script, checksum, success
   FROM billing_db.flyway_schema_history ORDER BY installed_rank;
   SELECT COUNT(*) AS bill_count FROM billing_db.bills;
   ```

**Partial failure.** MySQL DDL can commit individual statements. A failed command, timeout, or disconnected client can leave schema changes in place. Keep services stopped. In Workbench, read the Flyway histories and inspect `information_schema.columns`, `information_schema.statistics` and `SHOW CREATE TABLE` for the tables above. Compare the schema and backfill state with the verified backup and the ordered V2 statements. Restore the affected schema and its Flyway history together from the pre-migration backup using the authorized maintenance procedure, or obtain approval for a reviewed recovery plan. Preserve the other schema's state and recheck both before any new run. A Flyway history repair alone cannot undo DDL or restore data.

```sql
SELECT installed_rank, version, script, checksum, success
FROM doctor_db.flyway_schema_history ORDER BY installed_rank;

SELECT installed_rank, version, script, checksum, success
FROM appointment_db.flyway_schema_history ORDER BY installed_rank;
```

## Fixture approval and live checks

### Existing ADMIN password recovery

The owner completed the approved password-only reset for `phase4-admin-b7690a82993646f1a78302e488b193ba@example.test`. The terminal results confirmed Patient Service and Gateway health, the committed reset, and a normal Gateway login returning HTTP 200 with the ADMIN role and original account ID. A subsequent local check found no Java processes and no listeners on ports 8080–8083. This account recovery preceded the separately approved fixture testing.

```powershell
powershell.exe -NoProfile -File .\database\Recover-Phase5Admin.ps1 -CheckOnly
powershell.exe -NoProfile -File .\database\Recover-Phase5Admin.ps1
```

Use the second command from an interactive terminal with local MySQL running and ports 8080 and 8081 free. Enter the `medislot_patient` MySQL password and enter the chosen application password twice at the masked prompts. Type `RESET EXISTING ADMIN` after checking the displayed account. The helper verifies the active ADMIN and its UUID before and during the transaction, writes a BCrypt cost-12 hash to that one row, and tests ordinary Gateway login for the same UUID. Temporary services use loopback with Flyway and bootstrap disabled. Recovery neither creates fixtures nor changes the email, account role, status, or grants. If the helper reports a commit followed by a failed login check, investigate the login before attempting another reset. The reset alone leaves already-issued JWTs valid until expiry under their original signing key.

### Customize the existing ADMIN email and password

The operator reported that the update committed for `admin@gmail.com` and normal Gateway login returned HTTP 200 with the ADMIN role and original UUID. A subsequent local check found no Java processes and no listeners on ports 8080–8083. The commands below document the completed procedure for reference.

```powershell
powershell.exe -NoProfile -File .\database\Recover-Phase5Admin.ps1 -Customize -CheckOnly
powershell.exe -NoProfile -File .\database\Recover-Phase5Admin.ps1 -Customize -InspectOnly
powershell.exe -NoProfile -File .\database\Recover-Phase5Admin.ps1 -Customize
```

At the local masked prompts, use the scoped `medislot_patient` password and enter and confirm your chosen new ADMIN password. Type `UPDATE EXISTING ADMIN EMAIL AND PASSWORD` only after reviewing the source UUID and destination email. After that confirmation, the helper generates a temporary JWT signing key from 32 cryptographically random bytes, shares it only with the Gateway and Patient Service child processes, and drops its reference after stopping them. It does not print or persist the key, change environment configuration, or generate account credentials. The helper rechecks the unused address during the transaction, relies on the existing unique key to reject a racing claim, and changes only the email and BCrypt cost-12 hash of the active ADMIN. It verifies normal Gateway login with the new email and the original UUID. MySQL also updates `updated_at`. No recovery endpoint or new database permission is required.

### Fixture input and approval

**Authorization for generated values.** Offline package and fixture checks and database-only checks use no generated security credentials or UUIDs. Live continuation needs a temporary JWT signing key, two internal service tokens, a report UUID, and the Patient startup dummy BCrypt hash with its random UUID input and salt. For the remaining writes, the services generate command UUIDs for restoration, deactivation, and the winning overlapping request, candidate schedule UUIDs for both overlap requests, and four committed slot UUIDs. Only the winning candidate is stored. The saved shortening reuses its existing command UUID. Obtain approval before generating these values or allowing live writes.

**Data entry rule.** Obtain the user's exact values and explicit approval before any application record is inserted. The verifier requires a fixture file, checks that the addresses are unused, previews the exact values locally, and requires approval before startup and writes.

The Phase 4.1 fixture passwords were temporary. A valid existing ADMIN login is required to provision doctors through `POST /api/v1/admin/doctor-accounts`. Use a known authorized administrator and enter its password at the masked prompt. The existing first-admin bootstrap skips creation if any ADMIN already exists. If no administrator credentials are available, stop and obtain separate approval for account recovery or use an approved disposable database with no existing admin and the normal opt-in bootstrap. The verifier never resets passwords, promotes accounts, enables bootstrap or changes the Phase 4.1 fixtures.

Supply a JSON file outside the repository with these fields. Replace every placeholder with your approved fictional values. Keep passwords and administrator identity out of the file.

```json
{
  "patient": {"email":"<fictional @example.test address>","displayName":"<fictional display name>"},
  "doctorA": {"email":"<fictional @example.test address>","fullName":"<fictional name>","specialization":"<Doctor A specialization>","qualification":"<qualification>","experienceYears":0,"consultationFee":"<INR amount with two decimals>"},
  "doctorB": {"email":"<fictional @example.test address>","fullName":"<fictional name>","specialization":"<Doctor B specialization>","qualification":"<qualification>","experienceYears":0,"consultationFee":"<INR amount with two decimals>"},
  "updatedFee":"<different Doctor A INR amount with two decimals>",
  "initial":{"date":"<YYYY-MM-DD>","startTime":"<HH:mm>","endTime":"<HH:mm>","timeZone":"<UTC or IANA zone>","slotDurationMinutes":30},
  "shortenedEndTime":"<HH:mm>",
  "concurrentA":{"date":"<YYYY-MM-DD>","startTime":"<HH:mm>","endTime":"<HH:mm>","timeZone":"<UTC or IANA zone>","slotDurationMinutes":30},
  "concurrentB":{"date":"<YYYY-MM-DD>","startTime":"<HH:mm>","endTime":"<HH:mm>","timeZone":"<UTC or IANA zone>","slotDurationMinutes":30}
}
```

Use three distinct emails and distinct doctor names. Doctors may have different specializations, and existing profiles can remain in the directory. Doctors may include an optional `description`. Experience is an integer from 0 to 100. The initial window lasts two hours, and its shortened endpoint removes the final 30 minutes. The two concurrent windows each last two hours, overlap each other on a different date, and share a time zone. Times must align to `:00` or `:30` and avoid time-zone transitions. The preview includes rejection probes derived by reversing the initial window, offsetting the start by one minute, and resending the initial window. Approval covers those probes, the fee update, and soft deactivation of the new schedule.

The verifier walks the unfiltered directory with page size 1. It uses the returned total to scan every page, requires consistent page metadata and unique doctor IDs, and checks for both approved IDs wherever they appear. It then walks each approved specialization separately with a case-insensitive filter. Each result must belong to the requested specialization, and different specialties must exclude the other fixture doctor. Existing profiles can appear on unfiltered pages or on pages for their matching specialization. The approved file uses Cardiology for Doctor A and Dermatology for Doctor B. Its concurrent windows still target Doctor A.

Offline validation passed for the unchanged approved fixture. Mocked responses verified pagination with existing profiles, duplicate detection, and rejection of results from the wrong specialization. Maven `clean verify` passed 52 tests with zero failures, errors, or skips. Live verification awaits separate approval.

The first command validates the input and UTC conversion offline. The second command is for the separately approved live run.

```powershell
powershell.exe -NoProfile -File .\database\Verify-Phase5.ps1 -ValidateFixtures -FixtureFile '<path-to-approved-fixtures.json>'
powershell.exe -NoProfile -File .\database\Verify-Phase5.ps1 -FixtureFile '<path-to-approved-fixtures.json>'
```

The verifier checks the three runtime MySQL logins over TLS and checks the fixture emails before asking for `CREATE PHASE5 FIXTURES`. After approval, enter the three chosen fixture passwords at separate masked prompts. Each password must be nonblank, contain at least 12 characters, and fit within 72 UTF-8 bytes. Invalid input explains the specific rule and repeats the same prompt. Submit an empty prompt to cancel before service startup or any fixture writes. Once all three passwords are validated, the run starts four loopback services with Flyway and bootstrap disabled and Hibernate validation enabled for the database services. Enter the existing admin email locally and the password at the masked prompt. Gateway login must issue an ADMIN JWT, and Patient Service rechecks the active ADMIN role when provisioning doctors. Passwords and tokens stay in process memory. The sanitized report records fixture identifiers and outcomes. API checks use Gateway on 8080, with additional direct checks on 8081–8083.

Run the password prompt regression tests without a database or services:

```powershell
powershell.exe -NoProfile -File .\database\Test-Phase5FixturePasswords.ps1
```

The concurrency check holds the new doctor's InnoDB row in a JDBC transaction while submitting two overlapping requests for that doctor. It expects one HTTP 201 and one HTTP 409, checks that exactly one approved schedule is committed, and counts slots across both requested windows to ensure only the winner's four slots exist. The publication checks read the committed UTC slots, replay the recorded command, stop only the verifier's Appointment Service, check the pending and last-approved states, and retry after restarting that service. The report captures approved and pending IDs and slot UUIDs. Fixture emails are recorded before writes so a partial run can be investigated by exact email.

The planned outage test stops Appointment Service before delivery. It does not inject loss of a successful response after the receiver commits. Live reservation-conflict injection is deferred because the current system has no booking API and this run does not insert synthetic reservations into the live database. Reservation-conflict handling remains covered by an automated test.

The verifier stops only its child processes and checks that ports 8080–8083 are free. Its Git-ignored `database/phase-5.1-verification-<run-id>.log` contains results and fictional identifiers. After live verification, rerun `.\mvnw.cmd clean verify`.

## Time-zone correction and continuation plan

The live run in `phase-5.1-verification-3a2ecf731a2d4f598fae6fa856457bd3.log` created the approved accounts and profiles, updated Doctor A's fee, and published one schedule before the slot timestamp assertion failed. Independent Workbench reads confirmed that both the schedule's local `TIME` fields and the UTC `DATETIME(6)` fields had shifted by 5 hours 30 minutes. Hibernate's legacy JDBC binding treated the clock fields as Asia/Kolkata JVM time before binding with a UTC calendar. The code fix uses direct JDBC Java-time mappings for the Doctor schedule and embedded pending change, and for Appointment slots. The Flyway migration history and existing SQL types are preserved. The verifier continues to read stored UTC values directly.

### Targeted correction after separate approval

1. Stop all writers. In MySQL Workbench, use **Server → Data Export** and select `doctor_db` and `appointment_db` with every table, including both `flyway_schema_history` tables. Choose **Dump Structure and Data** and **Export to Self-Contained File**. Save a fresh `.sql` file outside the repository in restricted storage. Confirm Workbench reported success, record its SHA-256, and review the relevant rows from the export without displaying application secrets. Securely capture the current full rows for the affected schedule, associated pending change, four slots and publication receipt. The earlier V1 backup does not contain these fixtures and cannot serve as the targeted rollback copy.
2. Use an already-authorized maintenance connection on the local MySQL instance. Start one transaction and lock the exact Doctor A profile, schedule, pending-change row if present, publication receipt and slot rows. Resolve the target by Doctor UUID `1835e06e-128b-4b63-b542-792666fc8115` and schedule UUID `fec26c9d-6e73-4763-a8f6-630c77793089`. Confirm the previously observed values, that the schedule is active, and that all four slots are AVAILABLE and `schedule_retired=0`. Confirm the receipt matches the doctor's last revision and the pending-change row has a NULL command ID. If a pending command exists, stop and reconcile it before repair.
3. Check `appointment_db.appointments` for any history on the four exact slot IDs, including cancelled appointments. Check that the corrected window does not overlap another active schedule for Doctor A. Check for any other non-retired slot overlapping the corrected window, and for any other slot at one of the four target starts, including retired slots because the unique key includes them. Stop on any reference, collision, unexpected row or revision mismatch.
4. Correct the existing schedule's local `TIME` fields to `09:00:00` and `11:00:00` and its UTC `DATETIME(6)` fields to `2026-12-25 03:30:00` and `05:30:00`. Keep the date, time zone, duration and active status. If the consumed pending-change row still points to this schedule and contains the same shifted values, correct its copy in place. Preserve its NULL command ID. Set the four slot intervals by exact UUID as shown below. Use known absolute values and guard each update with the reviewed original fields so a repeat cannot apply another shift. Preserve all account and profile rows, slot states and publication identity and revision.
5. Before committing, verify all expected row counts and read back the exact corrected intervals, IDs and statuses. Check that the slot sequence is still contiguous and the reservation and conflict checks remain clear. Roll back on any mismatch or SQL error. Commit only the approved repair. If a committed repair later needs reversal, use the fresh row snapshots for a separately approved, guarded restoration of just those rows.

From the repository root, run the following syntax and scope check without MySQL. The default mode opens a read-only transaction and checks the exact old values, pending state, receipt, history and conflicts. Use the apply command only after separate database correction approval and the fresh backup. Enter an existing authorized maintenance login for both schemas and its password at the masked local prompt. The apply mode uses one transaction on the same MySQL server and reports commit only after the schedule, consumed pending row and four slots each match their expected affected-row counts and readbacks. If a commit is uncertain, inspect the actual state before retrying.

```powershell
powershell.exe -NoProfile -File .\database\Repair-Phase5Schedule.ps1 -CheckOnly
powershell.exe -NoProfile -File .\database\Repair-Phase5Schedule.ps1
powershell.exe -NoProfile -File .\database\Repair-Phase5Schedule.ps1 -Apply -BackupPath '<absolute path to fresh Workbench .sql export>'
```

The apply confirmation is `REPAIR EXISTING PHASE5 SCHEDULE`. The launcher rejects the known V1 backup and checks that the fresh file contains the expected V2 table and fixture markers. These checks supplement the Workbench backup review.

| Slot UUID | Corrected UTC start on Dec 25 | Corrected UTC end on Dec 25 |
| --- | --- | --- |
| `c08bd07e-94dc-4f9f-85b7-ce3439d54bd4` | 03:30 | 04:00 |
| `b178624a-eff4-470c-a0ad-f22f138f301b` | 04:00 | 04:30 |
| `d85c042c-3d6c-4bb0-9f02-5edda4e1c5ee` | 04:30 | 05:00 |
| `17aea364-3193-4e96-a157-d9b961dc9a36` | 05:00 | 05:30 |

### Historical continuation procedure

The operator reported a successful commit of exactly one schedule, one consumed pending row, and four existing slots. Independent Workbench queries confirmed Doctor A's active December 25 schedule uses `09:00–11:00` in `Asia/Kolkata` and stores `03:30–05:30` UTC. The four original appointment slot UUIDs are present with the intervals in the table above, all `AVAILABLE` with `schedule_retired=0`. The packaged Doctor and Appointment classes match the rebuilt classes and contain the direct JDBC annotations. Ports 8080–8083 were free and no Java processes remained at the readiness check.

This command was used for the pre-recovery checkpoint. The completed revision-five fixture state is outside that checkpoint. Any future live run requires separate approval:

```powershell
powershell.exe -NoProfile -File .\database\Verify-Phase5.ps1 -Resume -FixtureFile .\database\.env.phase5-fixtures.json
```

1. `AUTHORIZE PHASE5 CONTINUATION PREFLIGHT` allows the temporary JWT key, internal service tokens, report UUID, and the startup dummy BCrypt hash with its random UUID input and salt. Existing passwords are entered at masked prompts. The verifier requires the unchanged fixture hash, existing account and profile UUIDs, approved fees, and one of the exact shortening checkpoints below. Services listen only on loopback. The offline and database-only modes need no keys or generated UUIDs.
2. `RETRY SAVED PHASE5 SHORTENING` allows retry of the identified stored shortening only. The verifier re-reads both databases before sending a guarded POST to the existing retry endpoint. The endpoint enforces the expected command UUID while holding the Doctor row lock. An already complete revision-two checkpoint skips this prompt and POST. A mismatch or rejected receipt stops the run.
3. `RUN REMAINING PHASE5 CHECKS` permits restoration through the outage/retry check, soft deactivation, and the previously approved overlapping-window race. Restore, deactivate and the winning schedule need command UUIDs. Both overlapping requests generate candidate schedule UUIDs, with only the winner stored. Its four new slots also receive UUIDs. The original four slots remain present. The original replay and shortening PUT are skipped for this checkpoint.

### Continuation JDBC preflight regression

The interrupted continuation report `phase-5.1-verification-f8db8672fe8e4a22a56804ee5f58b238.log` passed the existing account, profile, fee and corrected schedule API checks. The committed schedule read then failed because the standalone JDBC helper parsed the ISO schedule date as a UUID. The failure preceded `RUN REMAINING PHASE5 CHECKS`, so the continuation did not reach its schedule writes.

The helper now checks the Doctor UUID and ISO date before loading the driver or connecting, and binds the parsed `LocalDate` as SQL `DATE`. It also validates mode, arity, database owner and mode-specific arguments before opening a connection in the other Phase 5.1 checks. The verifier reports invalid arguments, MySQL login/connection/query failures and unexpected results separately. Reports omit raw exception text, command arguments, credentials and response bodies from failed JDBC checks.

Run the isolated regression from the repository root:

```powershell
powershell.exe -NoProfile -File .\database\Test-Phase5Jdbc.ps1
```

The regression runs without MySQL, a JDBC driver or application credentials. It checks argument rejection before driver loading, the approved window's UTC conversion, sanitized PowerShell diagnostics and that a failed read bypasses both the write prompt and publication checks. The offline JDBC and fixture password regressions passed. The full Maven clean verify build passed across all seven service modules with 56 tests, zero failures, zero errors and zero skips. A separately approved continuation must still confirm the corrected query against MySQL and recheck the existing schedule, publication receipt and four slots before the write gate.

### Pending shortening checkpoint

The continuation report `phase-5.1-verification-afed55bc53414650b92b0c77bc021b2b.log` passed the corrected JDBC preflight and authenticated replay of the original publication. The shortening then returned HTTP 202. Independent Workbench reads confirmed this checkpoint:

| Item | Observed value |
| --- | --- |
| Doctor and schedule IDs | `1835e06e-128b-4b63-b542-792666fc8115` and `fec26c9d-6e73-4763-a8f6-630c77793089` |
| Approved schedule | 2026-12-25, 09:00 to 11:00 Asia/Kolkata, 03:30 to 05:30 UTC |
| Doctor and Appointment revisions | Both 1. Appointment's original receipt remains accepted. |
| Pending command | `d20966bd-e7c9-461d-a46a-73372b7ab89a`, for the original schedule ID |
| Pending window | 09:00 to 10:30 Asia/Kolkata, 03:30 to 05:00 UTC, 30-minute slots, active |
| Appointment slots | Four original UUIDs, all AVAILABLE, all retirement flags 0 |
| Appointment and reservation counts | Both 0 for the affected slots |
| Cross-schema access | Denied as expected |

Doctor staged the shortening. Appointment did not commit a revision-two decision or change the slots. The later operator-run read-only probe confirmed the mapping defect. Both native queries returned JDBC BIGINT (type -5) as `java.lang.Long`, and Hibernate returned `Long(0)`. Both Spring Data methods threw `ClassCastException` with the original primitive boolean declaration. The true JDBC scalar control also returned `Long`. The code now returns primitive `long` from both repository methods and checks for nonzero explicitly in reconciliation while preserving the predicates. The original run did not retain a downstream exception log.

#### Isolated native scalar reproduction

The isolated probe remains available for comparing repository results under MySQL 8.0.46, Connector/J 26.10.0, Hibernate ORM 7.4.15.Final, and Spring Data JPA and Commons 4.2.0. The initial read-only comparison was completed on the original scoped Appointment connection. A post-fix comparison and positive repository cases still require separate approval to execute.

See the [isolated scalar probe commands](PHASE-5.1-EXISTS-PROBE.md) for the exact Windows setup and the executable three-layer probe.

#### Narrow read-only repository probe

Use this initial diagnosis only after separate approval to connect to the original local MySQL instance. The probe uses the existing `medislot_appointment` password entered through a masked local prompt. It requires TLS, verifies MySQL 8.0.46, port 3306, the authenticated account and `appointment_db`, and runs the two existence queries in an explicit `START TRANSACTION READ ONLY` transaction. JDBC, Hibernate, and the Spring Data repository proxy share that connection. It rolls the transaction back on exit. It does not start Spring Boot or run Flyway, schema generation, publication services, or the continuation verifier.

```powershell
powershell.exe -NoProfile -File .\database\Probe-Phase5ExistsReadOnly.ps1
```

Append `-CheckOnly` to compile against the packaged Appointment libraries and test the connection guards, transaction sequence, rollback and sanitized diagnostics without connecting or prompting for a password. The isolated probe retains its separate entry point and target guards.

#### Diagnostics and recovery

Doctor and Appointment emit allowlisted publication events with the command UUID, revision, and an HTTP status for Feign HTTP errors. The verifier drains both service streams and saves only the recognized publication event text in its report. It excludes raw errors, headers, credentials, and bodies.

The checkpoint reader accepts the original revision-one receipt with the exact staged command, the exact revision-two receipt awaiting Doctor finalization, or the complete revision-two state. The original revision-one receipt is verified where it still exists. Appointment stores the latest receipt, so an already accepted revision-two checkpoint relies on its exact command UUID plus the earlier recorded revision-one evidence. The verifier checks all four original slots and their history before retrying. It expects both services at revision two, no pending command, a schedule ending at 10:30 local and 05:00 UTC, and only the final original slot blocked and retired afterwards.

The correction passed Maven `clean verify` across all seven service modules with 56 tests and zero failures, errors or skips. Offline checks passed for package and fixture validation, masked password handling, JDBC arguments and result shapes, diagnostic filtering, checkpoint approval gates, and the read-only probe guards. No post-fix MySQL probe, pending retry, or write-path test was executed.

### Deferred real MySQL write-path integration plan

The comprehensive isolated write-path suite is deferred. Live true results for the native reservation and history checks, conflict injection, forced rollback, response loss after Appointment commits, and the full UTC and Asia/Kolkata JVM test matrix remain unverified. Already-blocked retirement, retired slot adoption, superseded retries, and altered-payload replay remain policy follow-up.

Use verified backups of the versioned Appointment and Doctor schemas in a separately approved isolated MySQL 8.0.46 instance. For the shortening and checkpoint cases, use a verified corrected snapshot or apply the reviewed timezone repair to the isolated copy before testing. A backup taken before the shortened command was staged cannot serve as the staged checkpoint unless the exact state is separately approved and prepared on that copy. Verify its directory and loopback endpoint, keep the original server outside the test configuration, and use masked user-supplied setup and scoped test passwords. Request explicit approval for the isolated server UUID, any additional technical identifiers or credentials, and the exact reservation or appointment rows needed for positive cases. Use Flyway disabled and Hibernate validation enabled at service startup. Keep all writes on the isolated copy and stop only the temporary processes afterwards.

| Case | What to demonstrate on real MySQL |
| --- | --- |
| Native existence queries | On the restored slot without appointments, both repository results are zero. With separately approved isolated rows, an active reservation makes both nonzero. Cancelled history makes only the history check nonzero. Verify through JDBC, Hibernate and Spring Data. |
| Shorten, restore, deactivate | Use approved windows. Confirm revision, receipt, and pending state after each step. The last slot retires on shortening, reactivates on restoration, and all four retire on deactivation. Compare all original slot UUIDs and raw MySQL timestamps. |
| Time mappings | Repeat with UTC and Asia/Kolkata JVM defaults. Compare committed local `TIME`, UTC `DATETIME(6)`, pending values, and reloaded Hibernate records. Include a UTC date boundary if approved. |
| Conflict and locking | Check active reservation rejection with no slot mutation and history rejection when repurposing a slot. Check adjacency and different doctors. For overlapping create/create and create/update, synchronize after acquiring the Doctor row lock and prove one winner, one revision increment, no extra slots and no pending loser. |
| Transaction rollback | Inject failure after slot reconciliation but before a successful Appointment commit. Confirm that both the receipt and all slot rows roll back. Separately inject a Doctor finalization failure after Appointment accepts. |
| Replay and lost response | Send the exact command twice and compare row counts, UUIDs, receipt and states. Drop the response after Appointment commits, then use the same guarded Doctor retry and verify reconciliation without a second slot write. |
| Checkpoint continuation | Exercise staged, accepted-but-not-finalized, completed and mismatched checkpoints. Confirm the approval gates and prove the saved shortening never sends a fresh PUT. |

Before changing lifecycle policy, decide whether an already blocked slot should receive a schedule-retired flag, whether a different schedule may adopt a retired slot, and what a superseded retry should return when a later command has completed. Those branches were reviewed and left as-is. Payload fingerprinting for altered replays is a separate improvement and may need a schema change.

## Separately approved fixture cleanup

Use this procedure only after separate cleanup approval. It targets one run, including a partial run. Stop all writers. Use an authorized local maintenance session with existing SELECT and DELETE privileges. Keep the original Phase 4.1 records and the administrator used for the run.

1. Resolve the three exact fixture emails from the report against `patient_db.users`. Record only their user UUIDs and roles. Resolve the linked patient UUID through `patient_db.patients.user_id` and the clinical doctor UUIDs through `doctor_db.doctors.user_id`. Cross-check each against the report. A missing row after a partial run is acceptable only after reviewing the exact email and its expected role.
2. Preview the two doctors' `doctor_db.doctor_schedules`, `pending_schedule_changes`, `appointment_db.appointment_slots`, and `doctor_slot_publications`. Verify each identifier belongs to this run. Stop if any unexpected row was attached. Check `appointment_db.appointments` and `billing_db.bills` for references to the fixture patient, either fixture doctor, and the fixture slot IDs (where applicable). Proceed only if those counts are zero. Phase 5.1 creates no appointment or bill records.
3. In one transaction on the same local server, delete only previews confirmed as fixtures. Use explicit UUIDs in each predicate and match account UUIDs with exact emails and roles. The dependency order is slots and publication receipts, pending changes and schedules, clinical profiles, patient profile, then login accounts. Inspect `ROW_COUNT()` after each DELETE. Commit separately only if every count matches the preview and no error occurred. Otherwise roll back.

For example, the following are individual statements to adapt with the exact IDs. For multiple rows, use one keyed statement per row. Keep every listed ownership predicate.

```sql
START TRANSACTION;

DELETE FROM appointment_db.appointment_slots
WHERE slot_id = '<fixture-slot-uuid>' AND doctor_id = '<fixture-doctor-uuid>'
  AND source_schedule_id = '<fixture-schedule-uuid>';
SELECT ROW_COUNT();

DELETE FROM appointment_db.doctor_slot_publications
WHERE doctor_id = '<fixture-doctor-uuid>' AND command_id = '<last-fixture-command-uuid>';
SELECT ROW_COUNT();

DELETE FROM doctor_db.pending_schedule_changes
WHERE doctor_id = '<fixture-doctor-uuid>' AND schedule_id = '<fixture-schedule-uuid>';
SELECT ROW_COUNT();

DELETE FROM doctor_db.doctor_schedules
WHERE schedule_id = '<fixture-schedule-uuid>' AND doctor_id = '<fixture-doctor-uuid>';
SELECT ROW_COUNT();

DELETE FROM doctor_db.doctors
WHERE doctor_id = '<fixture-doctor-uuid>' AND user_id = '<fixture-doctor-account-uuid>';
SELECT ROW_COUNT();

DELETE FROM patient_db.patients
WHERE patient_id = '<fixture-patient-uuid>' AND user_id = '<fixture-patient-account-uuid>';
SELECT ROW_COUNT();

DELETE FROM patient_db.users
WHERE user_id = '<fixture-account-uuid>' AND email = '<exact-fixture-email>' AND role = '<PATIENT-or-DOCTOR>';
SELECT ROW_COUNT();
```

If a receipt has a NULL command ID in a reviewed partial run, match it explicitly with `command_id IS NULL` and the exact fixture doctor UUID. No approval to execute cleanup is implied by these examples.

