# Local MySQL setup on Windows

These steps use MySQL 8.0.46 and MySQL Workbench. You need a local administrative connection that can create databases, create users and grant privileges. Use that connection for provisioning. An approved fixture cleanup requires a local connection with existing SELECT and DELETE privileges.

## 1. Create the four databases

1. Open your local MySQL connection in Workbench. If prompted, enter your administrator password in Workbench.
2. Run the following read-only preflight in a SQL tab.

   ```sql
   SELECT SCHEMA_NAME, DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME
   FROM information_schema.SCHEMATA
   WHERE SCHEMA_NAME IN ('patient_db', 'doctor_db', 'appointment_db', 'billing_db');

   SELECT @@GLOBAL.partial_revokes, @@SESSION.sql_mode;
   ```

   If any of the four names already exist, confirm they are dedicated to MediSlot AI before continuing. Use strict SQL mode, which is enabled by default in MySQL 8.0.

3. Use **File → Open SQL Script** and open [init.sql](init.sql). Review its four statements and click the lightning bolt to execute the script. Refresh the **Schemas** panel. The script creates missing databases with `utf8mb4`. Existing databases keep their settings and contents.

## 2. Create one account per service

Run each statement individually in Workbench and save its generated password in your local password manager before moving on. Each account is restricted to local connections. If an account already exists, inspect its grants and use your existing password or rotate it deliberately.

```sql
CREATE USER 'medislot_patient'@'localhost' IDENTIFIED BY RANDOM PASSWORD;
CREATE USER 'medislot_doctor'@'localhost' IDENTIFIED BY RANDOM PASSWORD;
CREATE USER 'medislot_appointment'@'localhost' IDENTIFIED BY RANDOM PASSWORD;
CREATE USER 'medislot_billing'@'localhost' IDENTIFIED BY RANDOM PASSWORD;
```

Keep the result grids private. The SQL contains no passwords. MySQL returns each generated secret in the result grid. [MySQL password generation](https://dev.mysql.com/doc/refman/8.0/en/password-management.html)

With the default `partial_revokes=OFF`, run these grants. Keep the backslashes so MySQL treats the underscores as literal characters in database-level grants. If your server reports `partial_revokes=ON`, omit the backslashes and keep the underscores. Leave the server setting as it is. [MySQL GRANT syntax](https://dev.mysql.com/doc/refman/8.0/en/grant.html)

```sql
GRANT SELECT, INSERT, UPDATE, CREATE, INDEX, REFERENCES ON `patient\_db`.* TO 'medislot_patient'@'localhost';
GRANT SELECT, INSERT, UPDATE, CREATE, INDEX, REFERENCES ON `doctor\_db`.* TO 'medislot_doctor'@'localhost';
GRANT SELECT, INSERT, UPDATE, CREATE, INDEX, REFERENCES ON `appointment\_db`.* TO 'medislot_appointment'@'localhost';
GRANT SELECT, INSERT, UPDATE, CREATE, INDEX, REFERENCES ON `billing\_db`.* TO 'medislot_billing'@'localhost';
```

These schema-scoped grants cover the initial Flyway migrations, history writes, and basic application reads and writes. They include no global privileges, grant option, or rights on the other services' schemas. Review with `SHOW GRANTS FOR 'medislot_patient'@'localhost';` and repeat for the other accounts. Later migrations that need additional privileges should use a dedicated migration account and a separate restricted runtime account.

## 3. Set the environment and start a service

If the four databases and accounts are already provisioned, continue directly here. Start the local MySQL service before starting the applications. Use the schema-specific account listed below for each service.

Before starting Patient Service, set the JWT key using the [Phase 4 startup instructions](../README.md#configure-the-signing-key-and-launch). The database verifier generates a temporary key for its Gateway and Patient Service child processes.

Spring Boot does not automatically load arbitrary `.env` files. [.env.example](../.env.example) documents names and example connection settings. In a fresh PowerShell window at the repository root, run the following for Patient Service. Paste the generated service password only at the masked prompt.

```powershell
$env:PATIENT_DB_URL = 'jdbc:mysql://127.0.0.1:3306/patient_db?sslMode=REQUIRED'
$env:PATIENT_DB_USERNAME = 'medislot_patient'
$credential = Read-Host 'Patient Service MySQL password' -AsSecureString
$secretPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($credential)
try {
    $env:PATIENT_DB_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($secretPointer)
    .\mvnw.cmd -pl patient-service spring-boot:run
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($secretPointer)
    $credential.Dispose()
    Remove-Item Env:PATIENT_DB_PASSWORD -ErrorAction SilentlyContinue
}
```

Repeat in a separate PowerShell window for each service, substituting the prefix, database, username and module shown below. The password is passed through the process environment to Java. Avoid printing environment variables or using persistent system-wide assignments for secrets. Close the terminal when finished. The JDBC example requires TLS on local MySQL. For a remote database, use `sslMode=VERIFY_IDENTITY` with a trusted certificate.

| Variable prefix | Database | Username | Maven module | Health port |
| --- | --- | --- | --- | ---: |
| PATIENT | patient_db | medislot_patient | patient-service | 8081 |
| DOCTOR | doctor_db | medislot_doctor | doctor-service | 8082 |
| APPOINTMENT | appointment_db | medislot_appointment | appointment-service | 8083 |
| BILLING | billing_db | medislot_billing | billing-service | 8084 |

## 4. Verify with Workbench and Actuator

The first normal startup runs Flyway and creates the tables. In Workbench, refresh **Schemas → Tables** and query the migration history for the service you started, for example:

```sql
SELECT version, description, success
FROM patient_db.flyway_schema_history
ORDER BY installed_rank;
```

Version `1` should show success. Open `http://localhost:8081/actuator/health` and confirm HTTP 200 with `{"status":"UP"}`. Repeat for ports 8082–8084 and their databases. Restarting a service should leave V1 applied once. If there is a migration error, review the first Flyway exception and inspect the schema before retrying. MySQL DDL can commit individual statements even if a later statement fails.

## 5. Repeat the Phase 3.1 verification

The completed run verified all four TLS JDBC logins, exact schema grants and denial of cross-schema access. All four Flyway V1 histories and their expected tables, primary keys, local foreign keys, unique constraints and indexes passed. All seven health endpoints returned HTTP 200 with `{"status":"UP"}`. The appointment test rejected a duplicate reservation, accepted rebooking after cancellation and confirmed that rollback removed the test rows. Ports 8080–8086 were free after the verifier stopped its temporary services.

To repeat the live run, build the JARs with `.\mvnw.cmd clean verify`, then run the following from the repository root in an interactive PowerShell terminal. Make sure ports 8080–8086 are free.

```powershell
powershell.exe -NoProfile -File .\database\Verify-MySql.ps1 -CheckExecutables
powershell.exe -NoProfile -File .\database\Verify-MySql.ps1
```

The first command checks Windows executable resolution without credentials. The fix selects a single absolute Java path instead of passing multiple PowerShell search results to Windows as a single filename. In the live run, use the four masked password prompts and type `APPLY AND VERIFY` only if you approve the startup migrations and rollback-only test. The report is stored in the Git-ignored `database/phase-3.1-verification.log`. The Maven smoke tests remain credential-free. [Database design](../DATABASE_DESIGN.md)

## 6. Verify live Phase 4 identity

The local run on December 9, 2026 passed all 39 reported checks. The `medislot_patient` account connected to `patient_db` over TLS JDBC, matched the expected grants, and was denied access to the other schemas. The verifier checked the V1 history, tables, keys and indexes. Patient Service started with Hibernate schema validation while Flyway was disabled, and the final check confirmed the V1 history remained intact.

The three fictional logins worked with BCrypt-backed passwords, and the database checks verified BCrypt storage without returning hashes. The patient account had one linked profile, and rejected requests left no extra accounts. Gateway and Patient Service both enforced JWT validation and role-based access, including for calls made directly to Patient Service. Both health endpoints returned HTTP 200 with `{"status":"UP"}`. The verification processes stopped and ports 8080 and 8081 were free. Rollback after a forced profile-insert failure remains unverified. [HTTP results](../README.md#phase-41-live-results)

Run these commands from the repository root in an interactive Windows PowerShell terminal. Use the existing Phase 4 JARs or build them with `.\mvnw.cmd clean verify`. Start local MySQL and leave ports 8080 and 8081 free.

```powershell
powershell.exe -NoProfile -File .\database\Verify-Phase4.ps1 -CheckOnly
powershell.exe -NoProfile -File .\database\Verify-Phase4.ps1 -ReadOnly
powershell.exe -NoProfile -File .\database\Verify-Phase4.ps1
```

- `-CheckOnly` was verified with Java 25 and the packaged JARs. It checks the bundled JDBC driver, temporary JWT helper, and port availability without prompting for credentials or starting either service.
- `-ReadOnly` prompts for the `medislot_patient` password with masked input. It connects to the local `patient_db` using TLS and checks scoped grants, Flyway V1 history, and table metadata.
- The full run repeats the JDBC checks and requires a database with no ADMIN account. Enter `CREATE PHASE4 FIXTURES` only if you approve starting both services and creating a fictional patient login and profile, first-admin login, and doctor login. Press Enter to stop before service startup.

The verifier binds both services to loopback, disables Flyway and SQL initialization, and requires Hibernate schema validation. It uses one temporary signing key for both services. A Git-ignored `database/phase-4.1-verification-<run-id>.log` lists outcomes and all attempted fixture emails. The scoped account lacks DELETE privileges, so records remain after the run, including after a partial failure. A retained first admin prevents a second full bootstrap run. After the script finishes, run `.\mvnw.cmd clean verify` for the full automated suite.

## 7. Remove the Phase 4.1 verification fixtures after approval

The run recorded in `phase-4.1-verification-fa9a0c9996b742088f6b6e36dc5a8d09.log` created these records in `patient_db`. The other four emails in the report were rejected inputs and have no rows to clean up.

| Role | Account email | Linked patient profile |
| --- | --- | --- |
| PATIENT | `phase4-patient-b7690a82993646f1a78302e488b193ba@example.test` | `Phase 4 Demo Patient`, linked through `patients.user_id` |
| ADMIN | `phase4-admin-b7690a82993646f1a78302e488b193ba@example.test` | None |
| DOCTOR | `phase4-doctor-b7690a82993646f1a78302e488b193ba@example.test` | None |

The report omits the UUIDs. The preview below reads them from the database without selecting password hashes. Run the DELETE statements only after explicit cleanup approval. Stop the MediSlot application services first and use a local MySQL Workbench session with existing SELECT and DELETE privileges. Keep the service account's grants as provisioned.

1. Set the three exact emails and preview the rows in the same Workbench session. Confirm three accounts with their listed roles, one linked `Phase 4 Demo Patient` profile, and no profile on either other account.

   ```sql
   SET @fixture_patient = 'phase4-patient-b7690a82993646f1a78302e488b193ba@example.test';
   SET @fixture_admin = 'phase4-admin-b7690a82993646f1a78302e488b193ba@example.test';
   SET @fixture_doctor = 'phase4-doctor-b7690a82993646f1a78302e488b193ba@example.test';

   SELECT u.user_id, u.email, u.role, p.patient_id, p.full_name
   FROM patient_db.users AS u
   LEFT JOIN patient_db.patients AS p ON p.user_id = u.user_id
   WHERE u.email IN (@fixture_patient, @fixture_admin, @fixture_doctor);
   ```

2. Copy the four UUIDs from the preview into the variables below. Check for references from other services. Proceed only if each count is zero. If any reference exists, stop and review it separately.

   ```sql
   SET @patient_user_id = '<patient user_id>';
   SET @patient_id = '<patient patient_id>';
   SET @admin_user_id = '<admin user_id>';
   SET @doctor_user_id = '<doctor user_id>';

   SELECT COUNT(*) AS doctor_profile_references
   FROM doctor_db.doctors
   WHERE user_id IN (@patient_user_id, @admin_user_id, @doctor_user_id);

   SELECT COUNT(*) AS appointment_references
   FROM appointment_db.appointments WHERE patient_id = @patient_id;

   SELECT COUNT(*) AS bill_references
   FROM billing_db.bills WHERE patient_id = @patient_id;
   ```

3. In the same session, start a transaction. Delete the patient profile first because `patients.user_id` references `users.user_id`. Match every account on its UUID, exact email and expected role.

   ```sql
   START TRANSACTION;

   DELETE FROM patient_db.patients
   WHERE patient_id = @patient_id AND user_id = @patient_user_id
     AND full_name = 'Phase 4 Demo Patient';
   SELECT ROW_COUNT() AS deleted_profiles;

   DELETE FROM patient_db.users
   WHERE (user_id = @patient_user_id AND email = @fixture_patient AND role = 'PATIENT')
      OR (user_id = @admin_user_id AND email = @fixture_admin AND role = 'ADMIN')
      OR (user_id = @doctor_user_id AND email = @fixture_doctor AND role = 'DOCTOR');
   SELECT ROW_COUNT() AS deleted_accounts;

   SELECT COUNT(*) AS remaining_fixture_accounts FROM patient_db.users
   WHERE email IN (@fixture_patient, @fixture_admin, @fixture_doctor);
   SELECT COUNT(*) AS remaining_fixture_profiles FROM patient_db.patients
   WHERE patient_id = @patient_id OR user_id = @patient_user_id;
   ```

4. Execute `COMMIT;` separately only if there were no errors, exactly one profile and three accounts were deleted, and both remaining counts are zero. Otherwise execute `ROLLBACK;` in the same session.

If this fictional admin was the only ADMIN, deleting it leaves bootstrap eligible to create the first admin again on a later startup. Bootstrap still requires explicit enablement, an unused email and a valid password. If another ADMIN exists, Phase 4 bootstrap skips creation, including when that account is inactive.

## 8. Phase 5 migration and local setup

Phase 5 prepares two new Flyway migrations. Both V1 files remain intact.

- Doctor V2 adds active and time-zone metadata, UTC endpoints, a per-doctor publication revision, and a pending schedule change table. Existing V1 windows are interpreted as UTC during backfill. The schedule DELETE API updates state and keeps the schedule row.
- Appointment V2 records a publication revision and decision per doctor, and distinguishes retired slots from other blocked slots. Slot retirement uses UPDATE and keeps rows and foreign keys intact.

Both V2 migrations require ALTER privileges. Apply them only after separate live-verification approval, using an already-authorized migration connection. Keep the Doctor and Appointment runtime accounts scoped as provisioned. The earlier Phase 3.1 startup walkthrough used the V1-era JARs. Phase 5 disables Flyway by default for Doctor and Appointment Service. Enable it explicitly only for an approved migration run. The new Hibernate mappings require V2.

After both migrations have been approved and applied, start Patient Service (8081), Doctor Service (8082), Appointment Service (8083), and Gateway (8080). Use the existing per-service database environment settings and keep Hibernate `ddl-auto: validate`. Leave Flyway disabled in the Doctor and Appointment runtime processes.

| Environment variable | Set in |
| --- | --- |
| `JWT_SIGNING_KEY` | Gateway, Patient Service and Doctor Service. Use the same key. |
| `DOCTOR_IDENTITY_TOKEN` | Doctor Service and Patient Service. Generate an independent random value of at least 32 bytes before Base64 encoding. |
| `DOCTOR_PUBLICATION_TOKEN` | Doctor Service and Appointment Service. Generate a different independent random value of at least 32 bytes before Base64 encoding. |
| `PATIENT_SERVICE_URL`, `DOCTOR_SERVICE_URL`, `APPOINTMENT_SERVICE_URL` | Optional overrides in the caller's environment. Defaults use the existing local ports. |

Use process-scoped secrets with loopback for the local run and TLS for non-loopback deployments. The two internal contracts are service endpoints with no Gateway route. The Phase 4.1 fixture records are outside the Phase 5 walkthrough. [Postman walkthrough](../README.md#postman-walkthrough)

The Phase 5.1 preparation includes credential-free checks, a read-only database option, a separately gated Flyway launcher, and a fixture verifier. The runbook lists the migration changes, backup and recovery steps, and the separately approved cleanup procedure. [Phase 5.1 runbook](PHASE-5.1.md)

The post-migration read-only report confirms Patient V1 and Doctor and Appointment V2 with their scoped grants. The live fixture verifier requires an approved input file and an existing authorized ADMIN. [Verification evidence and fixture input](PHASE-5.1.md#fixture-approval-and-live-checks)

## 9. Phase 6.1 live appointment verification

Phase 6 implementation and the essential Phase 6.1 live run are complete. The guarded verifier used isolated MySQL at `127.0.0.1:3307` with UUID `f0805af8-f4c3-11f1-b4a4-04bf1b742e8b`. It checked the schema-scoped logins and grants, baseline Flyway histories, and approved patient, doctor, fee and slot fixtures before writes. Appointment V3 was applied and verified on that instance. The main MySQL instance on port `3306` did not receive V3 during this run.

| Check | Result |
| --- | --- |
| Maven `AppointmentMySqlTests` | **BUILD SUCCESS**. 1 test, 0 failures, 0 errors, 0 skipped. |
| Booking and access | Booking succeeded, duplicate and competing requests did not create extra reservations, and role and ownership checks rejected unauthorized requests. |
| Cancellation and rescheduling | A failed reschedule preserved the original reservation. Successful rescheduling and cancellation released the affected slots. |
| Final database state | Three new cancelled appointments, four durable idempotency receipts, and both approved slots released with no active reservations. |

The verifier stops its temporary application processes, restores process-scoped test environment variables, and disposes of masked credentials. A post-run check found no listeners on ports 8080–8083 and no matching test credential variables in the inspected process, user or machine scopes. The isolated MySQL listener remains available, and the verification records remain in its schemas.

Deferred coverage includes the assigned doctor's completion timing before and after the slot ends and advanced fault-injection tests, such as deliberately induced database failures and response loss after commit. The completed-appointment handoff remains part of Billing Service verification.

## 10. Phase 7 isolated billing verification plan

### Phase 7.1 results

The December 11, 2026 live checkpoint confirmed booking of appointment `c6231641-a0be-4256-9efa-25823e98d768` for 23:30–23:35 IST, HTTP 409 on early completion, and zero bills before completion. The verifier subsequently exited. The available session and logs contained the initial checkpoint and verifier source but no final console result or captured HTTP responses for the remaining stages. The verifier discarded child service output.

On December 12, read-only queries authenticated the isolated MySQL instance at `127.0.0.1:3307` with UUID `f0805af8-f4c3-11f1-b4a4-04bf1b742e8b` and confirmed the following.

| Database check | Confirmed result |
| --- | --- |
| Flyway | Appointment V1–V4 and Billing V1–V2 all succeeded. |
| Appointment | `COMPLETED` with the original slot still `BOOKED`, reserved, and active. |
| Delivery | Acknowledgment recorded and retry timestamp cleared. |
| Bill and payment | One bill in the isolated Billing schema. It belongs to the existing appointment and has fee and total of INR 800.00, status `PAID`, a payment timestamp, and a stored payment-key hash. |
| Uniqueness | Unique constraints on appointment ID and on the patient ID and payment-key hash pair are present. |

The prior targeted Maven run reported **BUILD SUCCESS** with **12 tests, 0 failures, 0 errors and 0 skipped**. The saved Surefire reports cover these cases.

| Suite | Coverage |
| --- | --- |
| `ApiGatewayApplicationTests` (3) | Health, JWT rejection and forwarding on the profile route, and routing and role restrictions for doctor and appointment endpoints against a stub. |
| `BillDeliveryTests` (3) | Stored snapshot sent before acknowledgment, failed delivery deferred and later acknowledged, and no call when the queue is empty. Feign and the repository are mocked. |
| `BillingServiceApplicationTests` (2) | Health and HTTP 401 for anonymous public and internal requests. The billing service and JWT decoder are mocked. |
| `BillsTests` (4) | Fee snapshot and repeat issuance through the atomic insert path, role restrictions, cross-patient read and payment rejection, and same-key replay with a stable result plus a different-key conflict. The repository is mocked and payment requests are sequential. |

### Essential live Billing API verification

**Essential verification completed on December 12, 2026.** The targeted verifier reused the existing completed appointment and paid bill. It verified the isolated patient database account over TLS after the approved password reset and confirmed its existing grants. The HTTP checks used the existing accounts and the original winning payment key.

| Live check | Result |
| --- | --- |
| Owner bill and history through the gateway | Both returned HTTP 200 and showed the single paid INR 800 bill. |
| Other patient | Bill detail returned HTTP 404. |
| Assigned doctor | Bill detail and patient history both returned HTTP 403. |
| Authenticated duplicate issuance | HTTP 204. The original row and bill count were unchanged. |
| Replay with the original winning payment key | HTTP 201 with the original amount and payment timestamp. |
| Final isolated database check | Exactly one paid bill remained, with the stored snapshot unchanged. |

The verifier stopped its Patient Service, Billing Service and API Gateway processes. Isolated MySQL remained available on port `3307`. The follow-up left port `3306` untouched. Phase 8 was not started.

### Unverified live scenarios

The original two-request payment race on a pending bill and the intermediate persisted retry while Billing was offline remain unverified live. The automated tests exercise sequential replay and a simulated delivery failure followed by success. The confirmed final MySQL state records acknowledged delivery and one paid bill.

### Original live workflow

The instructions below describe the initial approved run. Its preflight requires Patient V1, Doctor V2, Appointment V3, and an absent Billing schema and accounts. The existing Phase 7.1 fixture already contains the completed appointment and paid bill.

Approve the proposed isolated resources before running the workflow.

| Resource | Proposed value |
| --- | --- |
| Billing schema | `medislot_phase7_billing` |
| Billing runtime account | `medislot_p7_billing@127.0.0.1`, TLS required, schema-scoped SELECT, INSERT and UPDATE |
| Billing migration account | `medislot_p7_bill_migrate@127.0.0.1`, TLS required, schema-scoped Flyway privileges |
| Existing parties | Sanjay books, vardhan checks ownership isolation, and Dr. Shreyas Kulkarni completes the appointment. The existing INR 800 consultation fee is preserved. |
| One schedule window | Exact approved five-minute start and end. Use a UTC start aligned to five minutes, 4–20 minutes after launch, with both times on the same UTC date. |
| New identifiers | One schedule, its publication command, one appointment slot and one appointment use normal application identifiers. The bill reuses the appointment ID. |
| Operations | One booking key and two distinct simulated payment keys. The payment sends no body or card data. |

Use the five Phase 7 service JARs and an interactive PowerShell window. Supply the exact approved timestamp with a UTC offset and three approved keys. The timestamp and keys are non-secret arguments. At the prompt, type `VERIFY PHASE7 ISOLATED` only to authorize isolated account and schema creation, Billing V1/V2, Appointment V4, the approved schedule, booking, completion and simulated payment. All passwords and the independent Appointment-to-Billing token are entered through masked prompts. Use the existing isolated signing key, Doctor tokens, and existing account passwords. Supply the two user-chosen Billing passwords locally. The verifier keeps these values in memory and reuses them during the run.

```powershell
.\database\Verify-Phase7.ps1 -SlotStart '<approved ISO-8601 start>' -BookingKey '<approved booking key>' -PaymentKeyA '<approved payment key A>' -PaymentKeyB '<approved payment key B>'
```

The workflow publishes and books the approved slot through the gateway, checks early completion returns 409, and waits for the actual slot end. It completes the appointment while its own Billing process is stopped, confirms that a retry is recorded, and restarts Billing. It verifies the bill amount against the booking snapshot, replays bill issuance, checks patient history and cross-patient and doctor access, races two payment requests, and replays the winning key. Final checks require Appointment V4 and Billing V2, one completed appointment with its reservation intact, one acknowledged delivery, and one paid bill. The workflow stops its temporary applications and preserves the isolated data for review.

This run includes the completion timing check deferred in Phase 6.1. Administrator reads, cross-bill key reuse, fee changes after booking and advanced fault injection can be verified separately with approved fixtures. If the run stops after writes begin, inspect the recorded stage and isolated state before retrying. The verifier does not clear existing records.

## 11. Phase 9.1 live MCP verification

**Complete on December 12, 2026.** The verifier authenticated isolated MySQL on `127.0.0.1:3307` with UUID `f0805af8-f4c3-11f1-b4a4-04bf1b742e8b` before applying Appointment V5. V1–V4 history and checksums and the existing application row counts matched the preflight. The main MySQL database on port 3306 was untouched.

| Check | Verified result |
| --- | --- |
| Streamable HTTP | All seven authenticated tools passed. An unauthenticated request returned **401**. |
| Proposal and confirmation | Booking proposal left the slot available and created no appointment. Vardhan's confirmation returned **404**. Sanjay confirmed through Gateway, and replay returned **409** without a duplicate. |
| Appointment lifecycle | Appointment `086336ef-32b0-43d4-9c5f-3ee7dc07619c` kept its ID and INR 800.00 fee through booking, rescheduling and cancellation. |
| Final MySQL state | Exactly one new cancelled appointment, three consumed proposals and two completed idempotency receipts. Both approved slots were available without active reservations. |

The [persistent verification log](phase-9.1-verification.log) preserves the guarded credential recovery, intermediate checks and final PASS at 20:05:44 IST. [Verify-Phase91.ps1](Verify-Phase91.ps1) stopped its temporary Patient, Doctor, Appointment, Gateway and MCP processes after the run. A listener check confirmed ports 8080–8085 were clear.
## Optional Windows verification credential cache

The cache uses Windows DPAPI under the current Windows user. It stores only encrypted scoped MySQL runtime credentials in `%LOCALAPPDATA%\MediSlot\verified-mysql\<server UUID>\3307\`. Each account has a separate file. The helper accepts only the approved isolated server and account scopes. Keep these files local to the Windows profile.

From the repository root, use PowerShell to verify and cache an existing credential, or clear a cached entry:

```powershell
.\database\Manage-IsolatedCredentialCache.ps1 -Action VerifyAndCache -Account Patient
.\database\Manage-IsolatedCredentialCache.ps1 -Action Clear -Account Patient
```

Other account options are `Doctor`, `Appointment`, `Billing`, and `All`. Verification asks for the current password through a masked prompt when necessary. Clearing removes only the local encrypted files and leaves the MySQL accounts unchanged.

Set `$env:MEDISLOT_USE_DPAPI_CACHE = '1'` in the terminal before launching a supported live verifier, such as the local Phase 11.7 or 11.8 verifier. Omit the setting to use masked prompts for each run. Cache hits must pass a fresh TLS connection, isolated server UUID and port check, and scoped grant validation. A rejected or unreadable entry falls back to the current password prompt. Root, login passwords, JWT signing keys and Gemini keys still use masked prompts. Any guarded password recovery requires separate local confirmation.

Run `powershell.exe -NoProfile -File .\database\Test-IsolatedCredentialCache.ps1` to exercise DPAPI encryption with public probe values and simulated MySQL responses. This test does not contact MySQL or use the actual cache.

