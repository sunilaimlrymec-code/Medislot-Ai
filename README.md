# MediSlot AI

MediSlot AI is a Java portfolio project for healthcare appointment management. Patients will find doctors by specialization, book or change appointments, view consultation bills and simulate payments. Doctors will manage schedules and appointments. Administrators will oversee accounts and platform activity. A Spring AI assistant will use MCP tools to call the appointment APIs, with explicit patient confirmation for changes.

## Current status

The Maven reactor contains seven independently startable Spring Boot applications. The gateway uses WebFlux and the other six use Spring MVC. Each exposes Actuator health and has a JUnit HTTP health test. The standalone React frontend lives in `frontend/` and uses Vite and Tailwind CSS.

Patient, Doctor, Appointment and Billing use MySQL, Spring Data JPA and Flyway. Essential live verification is complete through Phase 7.1. Phase 7.1 confirmed one paid INR 800 bill on isolated MySQL, passed the live Billing access and idempotency checks, and passed 12 targeted automated tests. See the [Phase 7.1 results and unverified live scenarios](database/README.md#10-phase-7-isolated-billing-verification-plan).

See [PROJECT_PLAN.md](PROJECT_PLAN.md) for database ownership, the remaining roadmap and API contracts. [AGENTS.md](AGENTS.md) and the [Cursor project rule](.cursor/rules/medislot.mdc) describe the project conventions.

## Versions

| Component | Version |
| --- | --- |
| Java compilation target | 25 |
| Local JDK used for verification | 25.0.2 |
| Maven | 3.10.1 |
| Spring Boot | 4.2.0 |
| Spring Cloud | 2026.0.0 |
| Spring AI | 2.1.0 (managed by its BOM) |

## Build and test on Windows

From the project root in PowerShell, run:

```powershell
java -version
.\mvnw.cmd -v
.\mvnw.cmd clean verify
```

The Maven Wrapper pins Maven 3.10.1. You can also run `mvn clean verify` with an installed Maven. The suite includes seven health smoke tests and the Phase 4 identity and Phase 5 doctor tests. The database owners' smoke tests exclude database auto-configuration. Tests use mocked repositories and local HTTP servers to exercise security and Feign. The suite needs no MySQL credentials and applies no migrations. The first wrapper run and uncached dependencies require access to Maven Central.

Use JDK 25 for development and to run the packaged services. On Windows, point `JAVA_HOME` to the JDK directory and put its `bin` directory first on `Path`. Reopen PowerShell and check both version commands. Build and runtime verification used JDK 25.0.2.

The build emits a Spring Cloud Gateway validation deprecation warning and a Mockito dynamic-agent warning under JDK 25. Both were non-blocking.

## Start services individually

Run one of these commands from the project root, then open the corresponding health URL. For the database owners, complete the local MySQL setup and set the service environment variables in the same terminal. Patient Service, Doctor Service and Gateway need the same JWT key. Doctor and Appointment Service require the approved V2 setup and have Flyway disabled by default. Use **Ctrl+C** to stop the service. A healthy service returns `{"status":"UP"}`. [Database setup and Phase 5 requirements](database/README.md)

| Service and port | Start command | Health URL |
| --- | --- | --- |
| api-gateway (8080) | `mvn -pl api-gateway spring-boot:run` | [Health](http://localhost:8080/actuator/health) |
| patient-service (8081) | `mvn -pl patient-service spring-boot:run` | [Health](http://localhost:8081/actuator/health) |
| doctor-service (8082) | `mvn -pl doctor-service spring-boot:run` | [Health](http://localhost:8082/actuator/health) |
| appointment-service (8083) | `mvn -pl appointment-service spring-boot:run` | [Health](http://localhost:8083/actuator/health) |
| billing-service (8084) | `mvn -pl billing-service spring-boot:run` | [Health](http://localhost:8084/actuator/health) |
| mcp-server (8085) | `mvn -pl mcp-server spring-boot:run` | [Health](http://localhost:8085/actuator/health) |
| ai-assistant-service (8086) | `mvn -pl ai-assistant-service spring-boot:run` | [Health](http://localhost:8086/actuator/health) |

You can also run a packaged service after building, for example `java -jar patient-service/target/patient-service-1.0.0-SNAPSHOT.jar`. If a configured port is in use, identify its owner with `netstat -ano -p tcp` before starting the service.

Phase 3 and 3.1 are complete. The live run confirmed TLS JDBC login, exact grants and cross-schema denial for all four accounts. It verified one successful Flyway V1 migration per database and checked the expected tables, primary keys, local foreign keys, unique constraints and indexes. Each of the seven health endpoints returned HTTP 200 with `{"status":"UP"}`. MySQL rejected a duplicate reservation, accepted rebooking after cancellation, and retained no test rows after rollback. The temporary services were stopped and ports 8080–8086 were free.

### Verify the live MySQL setup

The Phase 3.1 verifier's full startup run uses the V1-era JARs. To repeat that historical check with those JARs in place, open PowerShell at the repository root with MySQL running and ports 8080–8086 free:

```powershell
powershell.exe -NoProfile -File .\database\Verify-MySql.ps1
```

For a credential-free startup check, append `-CheckExecutables`. On Windows, multiple Java installations or an Oracle PATH link can cause PowerShell to return several `java.exe` paths. The verifier now selects one absolute path, preferring `JAVA_HOME\bin\java.exe`, and launch-tests Java 25 and curl before prompting for passwords. The Maven Wrapper runs separately when building the JARs.

Enter each service password at its masked prompt. The script first checks the four JDBC logins and grants. It asks for `APPLY AND VERIFY` before starting any services, which can apply Flyway migrations, or inserting any rollback-only booking fixtures. Press Enter at that approval prompt to stop before changes.

After approval, the verifier starts and stops services individually, checks the four Flyway histories and schema metadata, runs the booking constraint and rollback check, and writes its results to `database/phase-3.1-verification.log`. The report excludes passwords and raw service logs.

## Phase 4 identity

Patient Service owns accounts and patient profiles. Controllers validate DTOs and delegate to a transactional service. Registration writes the account and its patient profile together. JPA repositories use the existing Flyway V1 tables. The database's unique email constraint remains the final check for concurrent registration attempts. Passwords are BCrypt hashes with cost 12. Passwords must fit BCrypt's 72-byte UTF-8 limit. New passwords require at least 12 characters.

The gateway verifies signed bearer tokens before forwarding protected routes. Patient Service verifies the token again and checks the account's current role and active status before loading a profile or provisioning a doctor login. The profile query uses the signed subject as the user ID. Tokens are stateless, use HS256, and expire after 15 minutes. Issuer is `https://medislot.local/patient-service` and audience is `medislot-api`. Use HTTPS for deployed API traffic. The symmetric key is shared by the two trusted local services. Both can sign with that key, so rotate it in both services if exposed. Rotation invalidates previously issued tokens.

| Method and path | Required access | Success |
| --- | --- | --- |
| POST /api/v1/auth/register | Public | **201** patient account and profile summary |
| POST /api/v1/auth/login | Active account | **200** bearer token and lifetime |
| GET /api/v1/patients/me | PATIENT | **200** own profile |
| POST /api/v1/admin/doctor-accounts | ADMIN | **201** doctor login account |

Profile access is read-only in this phase. The doctor provisioning endpoint creates a login in the Patient Service database. Doctor profiles are scheduled for Phase 5. Errors use Problem Details with a `code` property. Examples include `INVALID_INPUT` (400), `INVALID_CREDENTIALS` or `UNAUTHORIZED` (401), `FORBIDDEN` (403), `PROFILE_NOT_FOUND` (404), `DUPLICATE_EMAIL` (409), and `INTERNAL_ERROR` (500).

### Configure the signing key and launch

Set `JWT_SIGNING_KEY` to the same Base64-encoded key of at least 32 random bytes in the Gateway and Patient Service processes. The project does not load `.env.example`. To generate a local development key without printing it and pass it to both services, run this from the repository root in PowerShell:

```powershell
$keyBytes = New-Object byte[] 32
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try {
    $random.GetBytes($keyBytes)
    $env:JWT_SIGNING_KEY = [Convert]::ToBase64String($keyBytes)
} finally {
    [Array]::Clear($keyBytes, 0, $keyBytes.Length)
    $random.Dispose()
}
Start-Process powershell.exe -WorkingDirectory (Get-Location).Path `
    -ArgumentList '-NoExit', '-Command', '.\mvnw.cmd -pl api-gateway spring-boot:run'
```

The Gateway opens in a new PowerShell window and inherits the key. In the original window, follow [the Patient Service startup instructions](database/README.md#3-set-the-environment-and-start-a-service) to set `PATIENT_DB_URL`, `PATIENT_DB_USERNAME` and the masked `PATIENT_DB_PASSWORD`, then start Patient Service there. `PATIENT_SERVICE_URL` optionally overrides the gateway's default `http://localhost:8081`. Stop both services and close their terminals when done.

To create the first admin in a database you are authorized to write to, set `MEDISLOT_BOOTSTRAP_ADMIN_ENABLED=true` and `MEDISLOT_BOOTSTRAP_ADMIN_EMAIL` to an unused email in the Patient Service terminal. Set `MEDISLOT_BOOTSTRAP_ADMIN_PASSWORD` from a masked prompt before starting Patient Service:

```powershell
$secret = Read-Host 'First admin password' -AsSecureString
$pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
try {
    $env:MEDISLOT_BOOTSTRAP_ADMIN_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    $secret.Dispose()
}
```

Bootstrap only creates the first admin. It refuses to promote an account that already uses the configured email and leaves an existing admin unchanged. After the bootstrap run, stop Patient Service, clear all three bootstrap environment variables, and restart it for normal use.

### Verify with Postman

1. Send `POST http://localhost:8080/api/v1/auth/register` with **Body → raw → JSON**. Use a fictional email and enter a local test password in place of the placeholder.

   ```json
   {"email":"patient@example.test","password":"<test-password-at-least-12-characters>","displayName":"Demo Patient"}
   ```

   A **201** response looks like:

   ```json
   {"patientId":"<patient-uuid>","userId":"<user-uuid>","email":"patient@example.test","role":"PATIENT","displayName":"Demo Patient"}
   ```

2. Send `POST http://localhost:8080/api/v1/auth/login` with the same email and password. A **200** response contains:

   ```json
   {"accessToken":"<jwt>","tokenType":"Bearer","expiresIn":900}
   ```

3. Send `GET http://localhost:8080/api/v1/patients/me` with **Authorization → Bearer Token** set to the returned token. Expect the same profile fields. Clear the token and resend for **401**. Repeat the registration for **409**. A public registration body containing a `role` field receives **400**.
4. Send `POST http://localhost:8080/api/v1/admin/doctor-accounts` with the patient bearer token for **403**. To provision a doctor login, sign in with the bootstrapped admin, use that bearer token, and send `{"email":"doctor@example.test","password":"<local-doctor-password>"}`. Expect **201** with `userId`, `email` and `role: DOCTOR`.

5. For invalid registration, send `{"email":"invalid@example.test","password":"short","displayName":""}` and expect **400**. To check role assignment, add `"role":"ADMIN"` or `"role":"DOCTOR"` to a valid registration body with a fresh fictional email and expect **400** each time.
6. For invalid login, send `{"email":"patient@example.test","password":"<different-test-password>"}` and expect **401**. For valid login, use the original password and expect **200**. Use the provisioned doctor credentials to log in and send `GET /api/v1/patients/me` with the doctor's bearer token for **403**.
7. For an expired token, wait more than 15 minutes after issuing a patient token. For a tampered token, change the first character after the final dot in a fresh patient token. Expect **401** in both cases. Repeat the missing-token, expired-token, tampered-token and doctor profile checks on `http://127.0.0.1:8081` to check downstream enforcement. Check `GET /actuator/health` on both ports for **200** and `{"status":"UP"}`.

Use fictional credentials and enter them only in an unsaved local session. Keep bearer tokens out of saved requests, shared variables, exports and screenshots. The PowerShell verifier stops its services when it exits, so the interactive Postman walkthrough requires its own approved service startup and fixture creation.

### Phase 4.1 live results

The local verification on December 9, 2026 passed all 39 reported checks. The full Maven `clean verify` regression run also passed all 27 tests, including seven health smoke tests.

| Area | Verified result |
| --- | --- |
| MySQL and Hibernate | Patient Service connected to local `patient_db` over TLS JDBC with scoped grants. Cross-schema access was denied. Hibernate validated the schema with Flyway disabled, and the V1 history remained intact. |
| Registration and login | Fictional patient registration returned **201** and created one linked profile. Duplicate registration returned **409**. Invalid input and attempted ADMIN or DOCTOR role assignment returned **400** and left no extra accounts. Patient, admin and doctor logins returned **200**. Invalid credentials returned **401**. The database checks confirmed BCrypt storage for all three accounts without returning hashes. |
| JWT validation and profile access | Login returned a 15-minute bearer token. The valid patient JWT returned the same owned profile through Gateway and directly through Patient Service. Missing, expired and tampered tokens returned **401** on both ports. |
| Role enforcement | Bootstrap disabled left the database without an admin. Explicit bootstrap created the first admin, who provisioned a doctor login through Gateway with **201**. Gateway and direct Patient Service both returned **401** for unauthenticated doctor provisioning and **403** for provisioning by a patient or profile access by a doctor. |
| Health and shutdown | Gateway on **8080** and Patient Service on **8081** returned **200** and `{"status":"UP"}`. The verifier stopped its processes and confirmed both ports were free. |

The database checks confirmed the committed patient account and linked profile. Rollback after a forced profile-insert failure remains unverified. The sanitized report is Git-ignored. The three fictional accounts and the linked profile are documented with a cleanup procedure that requires explicit approval. [PowerShell verification and fixture cleanup](database/README.md#6-verify-live-phase-4-identity)

## Phase 5 Doctor Service

Doctor Service uses Spring MVC controllers, transactional services and Spring Data JPA repositories. It owns clinical profiles in `doctor_db.doctors` and dated working windows in `doctor_db.doctor_schedules`. The unique `doctors.user_id` stores the scalar ID of the Patient Service login. The schedule-to-doctor foreign key is local to `doctor_db`. Responses contain clinical details and an INR consultation fee as a decimal string. They omit the login ID, email and password hash.

### Endpoints and authorization

Use the Gateway base URL `http://127.0.0.1:8080/api/v1`. The same authorization rules apply on direct Doctor Service port **8082**.

| Method and path | Access | Success |
| --- | --- | --- |
| GET /doctors?specialization=Cardiology&page=0&size=20 | Any valid user JWT | **200** paginated active profiles |
| GET /doctors/{doctorId} | Any valid user JWT | **200** active clinical profile |
| POST /doctors | Active DOCTOR | **201** profile for the token subject |
| PATCH /doctors/{doctorId} | Active DOCTOR who owns the profile | **200** profile with supplied fields updated |
| GET /doctors/{doctorId}/schedule | Active DOCTOR who owns the profile | **200** approved windows, including deactivated ones |
| POST /doctors/{doctorId}/schedule | Active DOCTOR who owns the profile | **201** published window or **202** pending |
| PUT /doctors/{doctorId}/schedule/{scheduleId} | Active DOCTOR who owns the profile | **200** published replacement or **202** pending |
| DELETE /doctors/{doctorId}/schedule/{scheduleId} | Active DOCTOR who owns the profile | **200** soft deactivation or **202** pending |
| POST /doctors/{doctorId}/schedule/publication | Active DOCTOR who owns the profile | **200** publication completed or **202** still pending |

Directory results sort by full name, then doctor ID. Specialization matches case-insensitively. Pages are zero-based from 0 to 10,000, with sizes from 1 to 100. Defaults are page 0 and size 20. The response has `items`, `page`, `size` and `totalElements`.

Gateway and Doctor Service validate JWT signature, expiry, issuer and audience. Management endpoints use the signed JWT subject and check the current account with Patient Service. Doctor Service calls `GET /internal/v1/accounts/doctor` over OpenFeign with the original JWT and a separate `DOCTOR_IDENTITY_TOKEN` header. Patient Service checks both credentials and confirms the account still has the DOCTOR role and is active. Gateway exposes neither internal endpoint.

### Scheduling and publication

Use a single local calendar date with start and end times in UTC or an IANA time zone. Both times must fall on slot boundaries measured from local midnight. The duration must be 5–240 minutes and divide the window exactly. Ambiguous or nonexistent local times and windows crossing a daylight-saving transition are rejected. Doctor Service compares active windows in UTC and allows adjacent windows. Edits serialize on the owning doctor row before checking for overlaps.

Doctor Service stages one pending change per doctor and sends its command UUID, revision, schedule UUID and UTC window to `PUT /internal/v1/doctors/{doctorId}/schedule-publications` on Appointment Service. The internal request uses a distinct `DOCTOR_PUBLICATION_TOKEN` bearer credential. Both Feign clients use a 1.5-second connect timeout. Identity calls have a 3-second read timeout and publication has a 5-second read timeout.

Appointment Service applies the slot changes and records its decision in one transaction. Repeating the current command returns the recorded decision without inserting duplicate slots. Removed slots are blocked, and booked or actively reserved slots cannot be invalidated. Doctor Service applies the schedule change only after the receiver accepts it. On timeout or uncertain delivery the API returns **202**, the last approved schedule stays visible, and the doctor can retry the same command through the publication endpoint. New edits for that doctor receive **409** until the pending command is resolved. A slot conflict with a recorded rejection returns **409** and preserves the last approved schedule.

### Postman walkthrough

Run the Maven regression without credentials using `.\mvnw.cmd clean verify`. The suite uses Mockito and local HTTP servers for authentication, Feign contracts, and publication tests. The walkthrough below uses a separate, approved fictional doctor account. See the [local setup](database/README.md#8-phase-5-migration-and-local-setup) before running it.

1. Send `POST /doctors` with this JSON and copy the returned `doctorId`. Repeat the request for **409**. A patient token receives **403** on this POST.

   ```json
   {"fullName":"Demo Doctor","specialization":"Cardiology","qualification":"MD","experienceYears":8,"consultationFee":650.00,"description":"Fictional verification profile"}
   ```

   A successful response includes the fields below.

   ```json
   {"doctorId":"<uuid>","fullName":"Demo Doctor","specialization":"Cardiology","qualification":"MD","experienceYears":8,"consultationFee":"650.00","currency":"INR","description":"Fictional verification profile"}
   ```

2. Read `GET /doctors/{doctorId}` and search using `GET /doctors?specialization=cardiology&page=0&size=5`. Try `size=101` for **400**. Send `PATCH /doctors/{doctorId}` with `{"consultationFee":700.00}`. A second doctor receives **403** when patching the first doctor's profile.
3. Send `POST /doctors/{doctorId}/schedule` with the following raw JSON and copy the returned `scheduleId`.

   ```json
   {"date":"2030-02-01","startTime":"09:00","endTime":"11:00","timeZone":"Asia/Kolkata","slotDurationMinutes":30}
   ```

   A published response has this shape.

   ```json
   {"scheduleId":"<uuid>","publicationStatus":"PUBLISHED","schedule":{"scheduleId":"<uuid>","date":"2030-02-01","startTime":"09:00:00","endTime":"11:00:00","timeZone":"Asia/Kolkata","slotDurationMinutes":30,"startsAt":"2030-02-01T03:30:00Z","endsAt":"2030-02-01T05:30:00Z","active":true}}
   ```

4. Repeat the schedule creation for **409** overlap, or change the start to `09:10` for **400** alignment failure. Read the approved schedule with `GET /doctors/{doctorId}/schedule`. Update the window with `PUT /doctors/{doctorId}/schedule/{scheduleId}` and the same body with a new aligned end time. Send DELETE on that path and check that the response has `active: false`.
5. During the approved failure test, stop Appointment Service and submit a valid schedule change. Expect **202** and an unchanged approved schedule. Restart Appointment Service and send `POST /doctors/{doctorId}/schedule/publication` without a body to retry. Confirm the resulting slots appear once. Send a management request directly to port 8082 without a JWT for **401**, and repeat with a patient JWT for **403**.

In MySQL Workbench, a read-only check for the example window should show four available UTC slots before deactivation. Copy the actual IDs from the API responses into the query. After deactivation those rows should be blocked.

```sql
SELECT start_at, end_at, slot_status, schedule_retired
FROM appointment_db.appointment_slots
WHERE doctor_id = '<doctorId>' AND source_schedule_id = '<scheduleId>'
ORDER BY start_at;
```

Phase 5 uses dated windows and explicit publication retry. Recurring availability, automatic retries and booking are outside this increment. If an independent database restore leaves the two publication revisions out of sequence, diagnose and reconcile the two databases before editing that doctor's schedules again.

### Phase 5.1 live results

Phases 5 and 5.1 are complete. Maven `clean verify` passed **56 tests** across all seven service modules with zero failures, errors, or skips. The final local verification recorded **82 passing checks**. Doctor and Appointment reached publication revision **5** with no pending command. Guarded retry shortened the approved schedule, outage recovery restored its four original slot UUIDs, and soft deactivation retained those slots as blocked and retired. Exactly one concurrent overlap request succeeded and published four UTC slots. The report also verified the stored local clocks, scoped MySQL grants, cross-schema denials, Patient V1, Doctor and Appointment V2, and cleanup of ports 8080 to 8083.

The comprehensive isolated integration suite is deferred. Live reservation and history conflicts, fault-injected transaction rollback, response loss after Appointment commits, and a full UTC and Asia/Kolkata JVM test matrix remain unverified. [Phase 5.1 runbook](database/PHASE-5.1.md)

## Phase 6. Appointments

Send these requests through the gateway on port 8080 with an `Authorization: Bearer <access-token>` header.

| Method and path | Access | Success |
| --- | --- | --- |
| `GET /api/v1/slots?doctorId=<id>&from=<instant>&to=<instant>` | Active account | **200** page of available future slots within the UTC window |
| `POST /api/v1/appointments` | Active patient | **201** confirmed appointment |
| `GET /api/v1/appointments` | Active account | **200** page scoped to the patient, assigned doctor, or platform administrator |
| `POST /api/v1/appointments/{id}/cancel` | Owning patient or administrator | **200** cancelled appointment |
| `POST /api/v1/appointments/{id}/reschedule` | Owning patient or administrator | **200** appointment moved to a slot with the same doctor |
| `POST /api/v1/appointments/{id}/complete` | Assigned doctor | **200** completed appointment after the slot ends |

Pages default to `page=0&size=20`. The maximum page index is 10,000 and page size is 100. Booking and rescheduling accept `{"slotId":"<id>"}` and require an `Idempotency-Key` header of 1?128 visible ASCII characters. Each successful key belongs to the authenticated account and replays the original response. A key already used with different input returns **409**. Cancellation and completion accept an empty body.

### MySQL-backed verification

Appointment V3 adds the durable receipt table. Flyway remains disabled in the service configuration. Obtain separate approval for database setup and writes before verifying with MySQL. Use an approved test schema with Appointment V1?V3 applied and the gateway, Patient, Doctor and Appointment services connected to their corresponding test schemas.

The reusable suite calls the running gateway. It needs the following environment variables with values from the approved environment and fixtures.

- `APPOINTMENT_MYSQL_TEST_BASE_URL` for the test gateway.
- `APPOINTMENT_MYSQL_TEST_PATIENT_A_TOKEN` and `APPOINTMENT_MYSQL_TEST_PATIENT_B_TOKEN` for two active patients. Supply the token values through the local environment without the `Bearer` prefix.
- `APPOINTMENT_MYSQL_TEST_ORIGINAL_SLOT` and `APPOINTMENT_MYSQL_TEST_TARGET_SLOT` for two available future slots belonging to the same doctor.
- `APPOINTMENT_MYSQL_TEST_BOOK_A_KEY`, `APPOINTMENT_MYSQL_TEST_BOOK_B_KEY`, `APPOINTMENT_MYSQL_TEST_TARGET_BOOK_KEY` and `APPOINTMENT_MYSQL_TEST_MOVE_KEY` for approved unused idempotency keys.

Once approved, set `APPOINTMENT_MYSQL_TESTS=true` and run `mvn -pl appointment-service "-Dtest=AppointmentMySqlTests" test`. This suite writes through the normal API and leaves cancelled appointment history and receipts. For another run, supply unused approved keys and verify both slots are still available.

### Phase 6.1 live results

Phase 6 implementation and Phase 6.1 essential live MySQL verification are complete. Maven reported **BUILD SUCCESS** with **1 test, 0 failures, 0 errors, and 0 skipped**. The suite exercised booking, duplicate and concurrent booking prevention, cancellation, failed reschedule rollback and successful rescheduling, idempotency, and role and ownership enforcement.

Final database checks confirmed **three new cancelled appointments**, **four durable idempotency receipts**, and **both approved slots released with no active reservations**. Appointment V3 was applied and verified on the isolated MySQL instance on port **3307**. The main MySQL instance on port **3306** did not receive V3 during this run.

Phase 7.1 confirmed early completion rejection and the final completion-to-billing state. Advanced fault-injection tests remain deferred. [Phase 7.1 verification record](database/README.md#10-phase-7-isolated-billing-verification-plan)

For a manual pass, compare slot UTC boundaries with an approved local schedule. Check the patient, doctor and admin list scopes. Confirm that an inactive account receives **403**, an unrelated account receives **404** on an appointment mutation, and an assigned doctor receives **409** on early completion, then **200** once the slot has ended. With an approved fixture for a retired reserved slot, cancel the appointment and confirm the slot remains blocked.

## Phase 7. Billing Service

An assigned doctor's successful appointment completion queues bill delivery. Appointment Service sends the stored consultation fee in INR to Billing Service after the appointment transaction commits. Pending deliveries survive restarts and are retried after a failure. A repeated delivery uses the same appointment ID and never changes the existing bill or payment.

Send these requests through the gateway with a valid bearer JWT. Billing Service also checks that the account is active.

| Method and path | Access | Success |
| --- | --- | --- |
| GET /api/v1/bills | Patient | **200** paginated own billing history |
| GET /api/v1/bills/{id} | Owning patient or administrator | **200** bill details |
| POST /api/v1/bills/{id}/payments | Owning patient | **201** simulated payment and updated bill |
| GET /api/v1/admin/bills | Administrator | **200** paginated platform bill list |

The list endpoints use `page=0&size=20` by default, with a maximum page size of 100. Payment accepts an empty body and requires an `Idempotency-Key` header of 1 to 128 visible ASCII characters. A successful request moves a pending bill to paid. Repeating the same key for that bill returns the original paid result. Paying that bill with a different key or reusing a successful key for another bill owned by the same patient returns **409**. Other patients receive **404** for bills they do not own. The simulation collects no card details.

The private bill issuance endpoint uses an independent Appointment-to-Billing bearer token and has no gateway route. See the [isolated Phase 7.1 results and verification plan](database/README.md#10-phase-7-isolated-billing-verification-plan).

## Phase 8. Kafka billing delivery

Set `MEDISLOT_BILLING_DELIVERY_MODE` to the same value in Appointment and Billing. The default `rest` uses the existing internal HTTP endpoint and service token. Setting `kafka` selects Kafka publication and enables the Billing listener while denying internal HTTP issuance. `APPOINTMENT_BILLING_DELIVERY_ENABLED=true` starts the Appointment worker in either mode. During a planned mode change, stop the Appointment worker and drain any outstanding Kafka consumer lag before disabling the listener, then restart both services in the selected mode.

The `appointment.completed` topic uses the canonical appointment UUID as its string key. The JSON value contains `patientId`, `doctorId`, `consultationFee` as a decimal number, and `currency` as `INR`. Appointment retries unacknowledged sends. Billing uses the group `medislot-billing` and commits offsets after transactional bill issuance succeeds. Replays use the existing unique appointment ID.

Phase 8 and the essential Phase 8.2 live checks are complete. The December 12, 2026 run used native Kafka 4.4.0 in single-node KRaft mode on loopback port 9092 and isolated MySQL on port 3307. Appointment `62e3b002-e43b-4c9a-a19a-7a76496ae1d0` completed while Kafka was offline and retained its pending outbox delivery. Kafka accepted the event at offset 0 after restart. Billing recovered and issued one INR 800.00 bill. The exact replay at offset 1 advanced Billing's committed next offset to 2 and left the same single bill `PENDING`. [Phase 8.2 evidence and procedure](database/PHASE-8.2.md)

### Live Kafka verification

1. Obtain approval to provision and start Apache Kafka 4.4.0 in single-node KRaft mode, initialize its cluster ID, and start the existing isolated MySQL on `127.0.0.1:3307`. Use persistent broker storage, bind Kafka to loopback for the local run, and provision `appointment.completed` with one partition, replication factor one, and `cleanup.policy=compact`. Set the broker's offsets topic replication factor to one for the single-node local broker. Restrict topic writes to Appointment when using a broker accessible beyond the local machine.
2. Use the existing isolated database credentials and application authentication settings. Point all participating services to port `3307`. Confirm Appointment V4 and Billing V2 are already present. Set `MEDISLOT_BILLING_DELIVERY_MODE=kafka` and `SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092` in Appointment and Billing. Set `APPOINTMENT_BILLING_DELIVERY_ENABLED=true` in Appointment.
3. Use an approved eligible appointment with its stored fee, or obtain approval for a fixture that can be completed. With Kafka stopped, complete it as the assigned doctor and confirm the completion commits with `bill_delivered_at` unset. Start Kafka while Billing is stopped and confirm that the worker retries and records broker acknowledgement. Start Billing and confirm one bill appears with the stored fee and currency. To exercise the consumer retry path, temporarily interrupt Billing's access to its isolated database while it is running, then restore access and check that it consumes the pending record.
4. With approval to replay the record, republish the same key and payload and verify there is still one bill with the same amount and payment state. Confirm the Billing group catches up and the internal HTTP issue route rejects requests in Kafka mode.

## Phase 9. MCP Server

The MCP Server runs on loopback port **8085** by default and exposes stateless Streamable HTTP at `POST /mcp`. Send JSON-RPC with `Authorization: Bearer <patient access token>`, `Content-Type: application/json` and `Accept: application/json, text/event-stream`. MCP is accessible directly on the internal service address. Gateway exposes the separate confirmation route.

| Tool | Arguments | Result |
| --- | --- | --- |
| `search_doctors` | Optional `specialization`, `page`, `size` | Paged doctor profiles from the directory |
| `get_doctor_details` | `doctorId` | Public doctor profile and fee |
| `get_available_slots` | `doctorId`, ISO-8601 instants `from` and `to`, optional `page`, `size` | Paged slots with UTC start and end |
| `get_my_appointments` | Optional `page`, `size` | Caller-owned patient history with fees and currency |
| `book_appointment` | `slotId` | Booking proposal |
| `cancel_appointment` | `appointmentId` | Cancellation proposal |
| `reschedule_appointment` | `appointmentId`, destination `slotId` | Rescheduling proposal for the same doctor |

Paged calls default to page 0 and size 20. Tools return structured data or a structured error with a stable `code` and a safe `message`. Proposals return `CONFIRMATION_REQUIRED`, an opaque proposal ID, the operation, applicable slot details and an expiry of at most five minutes. Proposing leaves appointment and slot reservations unchanged. Review the proposal and explicitly send an authenticated, bodyless `POST /api/v1/appointment-proposals/{id}/confirm` through Gateway as the proposing patient. Wrong-owner proposals return 404. Expired, already-confirmed or stale proposals return 409. Direct manual appointment routes continue to work with their established contracts.

Phase 9 and the essential Phase 9.1 live verification are complete. All seven tools passed over authenticated Streamable HTTP. The live run applied Appointment V5 on isolated MySQL **3307**, then booked, rescheduled and cancelled appointment `086336ef-32b0-43d4-9c5f-3ee7dc07619c`. An unauthenticated MCP request returned **401**, cross-patient confirmation returned **404**, and replay returned **409**. The booking proposal left the slot available until confirmation. Final MySQL checks found one new cancelled appointment, three consumed proposals, two completed idempotency receipts and both slots available. [Phase 9.1 verification record](database/README.md#11-phase-91-live-mcp-verification)

## Phase 10. AI Assistant

Send a patient bearer JWT to `POST /api/v1/assistant/messages` through Gateway on port **8080**. The database-free Assistant Service on **8086** validates the JWT again. Spring AI 2.1.0 ChatClient uses **Gemini 3.1 Flash-Lite** with the paid Gemini Developer API project you configure.

```json
{"message":"Find doctors in cardiology"}
```

A successful response has a server-generated `conversationId`, a `status`, and a display `message`. Depending on the action it includes `results.doctors`, `results.slots`, `results.appointments`, or a `proposal`. Send the same `conversationId` with the next message to refer to prior results.

```json
{
  "conversationId": "<returned conversation UUID>",
  "status": "ANSWERED",
  "message": "Here are the matching doctors.",
  "results": {"doctors": [{
    "doctorId": "1835e06e-128b-4b63-b542-792666fc8115",
    "fullName": "Dr. Shreyas Kulkarni",
    "specialization": "Cardiology",
    "qualification": "MBBS, MD, DM (Cardiology)",
    "experienceYears": 8,
    "consultationFee": "800.00",
    "currency": "INR"
  }]}
}
```

`NEEDS_CLARIFICATION` asks the patient for more information. `CONFIRMATION_REQUIRED` includes a proposal ID, operation, expiry and applicable current and destination slots. Display the proposal and use the existing bodyless `POST /api/v1/appointment-proposals/{id}/confirm` only in response to an explicit patient action. This endpoint returns the actual book, reschedule, or cancellation outcome. A chat message cannot execute confirmation.

Each turn allows one validated MCP tool call. Tool arguments are resolved locally from user selections and held context. The model sees a scheduling vocabulary and references such as `doctor1` and `slot2`. Raw messages, account identifiers, dates, appointment records, credentials and MCP payloads are kept out of the provider prompt. The Assistant constructs factual results from MCP data and discards model-generated prose. A new synchronous legacy Streamable HTTP client attaches the validated JWT to the internal MCP request only. Proposal calls are never automatically retried.

Conversation memory holds up to **128** conversations and up to **20** doctor, slot or appointment references per conversation. It stores the current selections and date window without a raw transcript. Idle conversations expire after **15 minutes** and context clears on restart. Turns are serialized per conversation. A turn that waits more than one second returns `CONVERSATION_BUSY`. The Gemini request has an eight-second timeout and MCP initialization and invocation each have a three-second timeout.

| Environment variable | Purpose |
| --- | --- |
| `GEMINI_API_KEY` | User-supplied key from the approved paid Gemini project, injected into Assistant only |
| `JWT_SIGNING_KEY` | Existing signing configuration shared by the authenticated services |
| `MCP_SERVER_URL` | Assistant's full internal MCP URL, default `http://127.0.0.1:8085/mcp`. Non-loopback connections require HTTPS. |
| `ASSISTANT_SERVICE_URL` | Gateway's Assistant base URL, default `http://127.0.0.1:8086` |
| `MCP_APPOINTMENT_PROPOSAL_TOKEN` | Existing proposal credential injected into MCP and Appointment only |

Phase 10 is complete. All **10** focused tests passed, and Maven packaged Assistant and Gateway on Java 25. The suite exercised all seven tools through a loopback MCP HTTP stub, provider and MCP failure handling, authenticated routing, JWT isolation, memory limits and rejection of fabricated booking success.

### Phase 10.1. Live Gemini and MCP verification

Phase 10.1 completed on December 13, 2026, on isolated MySQL **3307** with Appointment V5. The original run verified cardiologist discovery, doctor details and slot availability, patient-owned appointment history, and conversation isolation. Its fifth Gemini turn returned `MODEL_TOOL_INVALID`. A read-only checkpoint found zero proposals, appointments, and receipts from that turn and confirmed both slots were available. [Original verification log](database/phase-10.1-verification.log) · [Read-only checkpoint](database/phase-10.1-readonly.log)

The `-ResumeAfterTurn5` continuation used three additional Gemini turns. Sanjay proposed booking Dr. Shreyas Kulkarni on December 27, 2026, from 10:00 to 10:30 IST at INR 800. Conversational `yes` left the slot unreserved. Explicit confirmation through Gateway booked the appointment, then moved it to 10:30–11:00 IST and cancelled it after separate confirmations. The final checks found one cancelled appointment, three consumed proposals, two completed idempotency receipts, and both slots available. The verifier stopped all six temporary application services. [Continuation log](database/phase-10.1-continuation.log)

## Phase 11. React frontend

Phases 11.1 and 11.2 are complete. Live patient and doctor sign-ins on isolated MySQL 3307 verified Gateway forwarding, role guards, logout, refresh, and expiry. Registration success and duplicate handling passed with browser-intercepted responses. Live admin sign-in is deferred to Phase 11.6. [Frontend verification](frontend/README.md#verification)

Phase 11.3 is complete. Live React checks on isolated MySQL 3307 verified Sanjay's dashboard and profile, patient-owned appointment history, Cardiology filtering, Dr. Shreyas Kulkarni's INR 800 fee, and both December 27 slots shown in IST. [Patient dashboard and API contracts](frontend/README.md#patient-dashboard-and-discovery)

Phase 11.4 completed essential live verification on **December 13, 2026 at 13:12:30 IST**. Sanjay explicitly confirmed booking through React and Gateway, rescheduled with the same doctor, and cancelled appointment `62852f42-e7bd-4187-9db7-7d76babaf986`. Read-only checks on isolated MySQL 3307 confirmed that the appointment kept its ID and INR 800 fee and remained in cancelled history. Exactly three live mutations, two browser-generated idempotency keys, and one Sanjay login JWT left one new cancelled appointment and two completed receipts, with both slots released. Guarded Patient credential recovery preserved the existing grants, Chrome reported zero console errors, and all four temporary services stopped. [Verification results](frontend/README.md#verification) · [Live verification log](database/phase-11.4-live.log)

Phase 11.5 is complete. The Doctor-only Gateway route `GET /api/v1/doctors/me` reuses the existing ownership-checked profile lookup. Five live React mutations on isolated MySQL 3307 updated and restored the INR 800 fee, then created, shortened, and retired a temporary IST schedule. Doctor and Appointment finished synchronized at revision 10, and the original schedule and all eight appointments were preserved. Live appointment completion is deferred because none was eligible. [Doctor workspace and API contracts](frontend/README.md#doctor-workspace) · [Live verification log](database/phase-11.5-live.log)

Phase 11.6 is complete. On December 13, 2026 at 19:25:03 IST, the read-only Admin continuation verified HTTP 200 sign-in, dashboard totals of one active doctor, eight appointments and two bills, the filtered directory, appointment pagination, billing, and role restrictions. Admin mutation forms were verified offline with intercepted responses. [Admin verification](frontend/README.md#verification) · [Original live log](database/phase-11.6-live.log) · [Passing continuation](database/phase-11.6-live-continuation.log)

Phase 11.7 is complete. Patient bill history, invoice details, and explicitly confirmed simulated payments passed offline and live verification. One simulated payment through Gateway marked Sanjay's existing INR 800 bill PAID in isolated MySQL. [Billing and simulated payments](frontend/README.md#patient-bills-and-simulated-payments)

Phase 11.8 is complete. The live React chatbot used Gemini and MCP to find Dr. Shreyas Kulkarni in Cardiology and show both December 27 availability windows in the same conversation. Chrome displayed INR 800.00 and IST times. The read-only run left application records unchanged. [Patient AI Assistant](frontend/README.md#patient-ai-assistant) · [Live log](database/phase-11.8-live.log)

Phase 11.9 is complete. ESLint, the production build, and offline Chrome integration checks passed across Patient, Doctor, and Admin workflows. Existing live evidence covers JWT expiry and approved mutations. [Offline regression log](database/phase-11.9-offline.log)

## Phase 12 local launch

Use Windows PowerShell, Java 25, the Node.js version supported by `frontend/package.json`, and the existing isolated MySQL instance on port 3307. The isolated schemas must already have the supported migrations applied. From the repository root:

```powershell
.\mvnw.cmd clean verify
npm --prefix frontend ci
npm --prefix frontend run build
$env:MEDISLOT_USE_DPAPI_CACHE = '1'
.\Start-MediSlot.ps1 -CheckOnly
.\Start-MediSlot.ps1
```

Open **http://localhost:4173**. Keep the launcher open. In a second PowerShell window in the same Windows session, run:

```powershell
.\Stop-MediSlot.ps1
```

The launcher checks ports 8080–8086 and 4173, starts the seven services and Vite production preview on loopback, and stops only the processes it owns. Preview serves the built React files and forwards `/api/v1` to Gateway. If the artifacts and dependencies already exist, start at the environment setting and skip the build commands. Vite preview is for local verification, with external hosting subject to separate approval.

The launcher revalidates scoped accounts against the expected server UUID, TLS, and grants. With DPAPI cache reuse enabled, all four cache entries must already exist. It prompts for the existing shared JWT signing key, Doctor identity and publication tokens, the MCP proposal token, and the Gemini key. The launcher disables Flyway, SQL initialization, and Admin bootstrap. Start the isolated MySQL instance separately. [DPAPI credential cache](database/README.md#optional-windows-verification-credential-cache)

| Integration | Local configuration and evidence |
| --- | --- |
| Gateway and JWT | React uses relative `/api/v1`. Gateway forwards to loopback ports 8081–8084 and 8086. Services share the existing signing key and enforce role and ownership checks. [Authentication](database/phase-11.2-live.log) |
| MySQL and Flyway | Scoped isolated schemas use TLS on port 3307 and Hibernate schema validation. Expected migration levels are Patient V1, Doctor V2, Appointment V5, and Billing V2. Migrations require a separate approved operator run. [Database setup](database/README.md) |
| Kafka billing | The launcher starts or reuses the existing Phase 8.2 broker at `127.0.0.1:9092` and checks the `appointment.completed` topic before starting Billing and Appointment in Kafka mode. The Appointment worker retries undelivered completions automatically. [Kafka evidence and procedure](database/PHASE-8.2.md) |
| Spring AI and MCP | Gateway routes assistant chat to 8086. The assistant uses the existing Gemini key and calls authenticated MCP at `127.0.0.1:8085/mcp`. Proposal confirmation goes separately through Gateway to Appointment. [Live assistant evidence](database/phase-11.8-live.log) |

#### Minimal full-system smoke plan

1. Run the launcher and check that all seven actuator endpoints report UP. Open React on 4173 and confirm a guest is redirected from protected pages.
2. After approval for new login JWTs, use the existing Patient, Doctor, and Admin accounts to open the appropriate dashboards and perform read-only Gateway checks. Verify role restrictions, logout, Doctor availability, and the existing bill history.
3. Use the existing Kafka and Gemini/MCP evidence for normal local readiness. Any new paid assistant turn or appointment, billing, or Kafka-delivery mutation needs separate approval. Confirm that protected data and assistant confirmation routes reject guest access during the smoke check.
4. Run the shutdown script and confirm the launcher-owned service ports and preview port are released.

Phase 12 Maven `clean verify` passed across all seven modules with 92 tests passed and one opt-in live MySQL concurrency test skipped. The frontend production build and launcher artifact preflight passed. The combined live smoke run and external deployment remain pending. [Maven build log](database/phase-12-maven.log)

From the repository root, install the frontend dependencies and start Vite.

```powershell
cd frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173). Run `npm run lint` and `npm run build` from `frontend/`. Authentication uses the `/api/v1` Gateway proxy on port 8080, with Patient Service on 8081. [Frontend and authentication setup](frontend/README.md)

## Maven layout

The root `pom.xml` lists the seven backend modules and supplies the shared Java, dependency and plugin configuration. Each child `pom.xml` declares the dependencies that service uses and enables packaging as an executable Spring Boot JAR. Each service contains its application entry point in `src/main/java`, its port and health configuration in `src/main/resources/application.yml`, and its health test in `src/test/java`. The separate `frontend/` directory has no POM.

## Phase 13.1 - Floating Patient assistant

Open the blue doctor avatar on any Patient page for AI appointment help. My Bills retrieves your bills in chat. Minimize, close or switch pages to resume in the widget or full AI Assistant. New conversation resets the chat. Logout and refresh clear its in-memory history. Appointment changes still require explicit confirmation.

## Phase 13.2 - Patient billing in chat

Ask "Show my bills", "How much should I pay?" or "Show my paid bills". Ask about "bill 1" from the latest list for details. View Billing opens the existing invoice page for simulated payments. Chat shows up to 20 bills and only totals complete pending results.

The Patient-only MCP reads use the existing Billing API on port 8084 (override with BILLING_SERVICE_URL). get_my_bills accepts page, size and optional PENDING or PAID status. get_bill_details accepts billId. Billing requests and greetings bypass Gemini. Type "open billing" for a local navigation link.

## Phase 14.1 - Optional local retrieval

The AI Assistant uses Spring AI 2.1.0 with the existing Gemini client and `gemini-embedding-2` configured for [768 dimensions](https://ai.google.dev/gemini-api/docs/embeddings). The [Qdrant vector store](https://docs.spring.io/spring-ai/reference/api/vectordbs/qdrant.html) uses cosine distance. Retrieval is off by default. Startup makes no embedding calls.

1. With Docker Desktop installed using WSL 2, run `.\Start-Qdrant.ps1`. It starts or reuses the local `medislot-qdrant` container from `qdrant/qdrant:v1.18.3`. The named volume `medislot-qdrant-storage` persists data at `/qdrant/storage`. The seven Java services stay on the host.
2. The script checks readiness and loopback-only HTTP 6333 and gRPC 6334. It creates `medislot_knowledge_base` only if absent. Check `(Invoke-RestMethod http://127.0.0.1:6333/collections/medislot_knowledge_base).result.config.params.vectors` for size 768 and Cosine.
3. To enable lazy retrieval, set `$env:MEDISLOT_RAG_ENABLED = 'true'` before launching MediSlot. Run `docker --context desktop-linux stop medislot-qdrant` to stop only Qdrant. Chat and MCP remain independent.

## Phase 14.2 - Patient knowledge guides

Run `.\Import-Knowledge.ps1` to check the [seven reviewed guides](ai-assistant-service/src/main/resources/knowledge) against local Qdrant without calling Gemini. After approval, `.\Import-Knowledge.ps1 -Ingest` prompts for the existing key with input hidden and embeds only missing guides. Changed text or additional chunk IDs require review. Defaults are 800 characters per chunk, three search results and a 0.4 similarity threshold (`RAG_CHUNK_CHARS`, `RAG_TOP_K`, `RAG_THRESHOLD`).

When enabled, general help questions use fixed public queries. Gemini selects passages from verified guides and both chat views cite the filename. Missing evidence or an unavailable provider produces a fallback. Live doctor, appointment and bill requests still use MCP. Live guide queries can incur embedding and chat charges.

## Phase 15 - Final verification status

On 2026-12-15, zero-cost read-only checks confirmed HTTP 200 from services on ports 8080–8086, Qdrant 1.18.3 health, and seven stored knowledge-guide vectors with 768 dimensions and Cosine distance. Unauthenticated requests to Billing and MCP were rejected with HTTP 401. No application records changed.

The user approved up to eight additional Gemini API calls for final verification; zero were used. Live RAG answers/citations, general-knowledge fallback, authenticated MCP doctor/appointment/billing retrieval, ownership, diagnosis safety, and current-session continuity remain pending because this executor has no reusable PATIENT bearer session. The assistant endpoint requires PATIENT authorization. Earlier offline tests, Phase 11.8 live MCP evidence, and the user's manual UI checks remain separate prior evidence and were not repeated here.

## Conversational healthcare information and routing

Patient messages are routed locally before any model call:

- General health education (including common symptoms, prevention, skincare and specializations) uses Spring AI with the configured Gemini model. Only the current question and up to two recent health question/answer turns are sent; database patient records are not added. The model is instructed not to diagnose, prescribe or invent sources or live MediSlot data.
- MediSlot workflow and policy questions use the reviewed Qdrant guides and source citations when RAG is enabled.
- Live doctor searches, doctor availability, appointments and bills use authenticated MCP tools. Named doctor availability supports date formats such as `16th December 2026`; a follow-up like `what about tomorrow` advances from the last requested date. Common `available` misspellings are normalized locally.
- Diagnosis and prescription requests receive a safe local response. Emergency warning phrases receive urgent-care guidance without a Gemini or MCP call. Appointment changes still require the separate explicit confirmation flow.

### Phase 15 checkpoint on 2026-12-17

Phase 15 remains open. No application listener was present on 8080 through 8086 during inspection. The standard launcher JAR was already executable and identical to both earlier Phase 15 copies. The new build is at `ai-assistant-service/target/ai-assistant-service-1.0.0-SNAPSHOT.jar` (SHA-256 `8F9BEB2F51320FFD45D101684C3F554A5604066139FB7523312ECFDB62A294FF`). Seven compiled routing classes matched the packaged bytes. Use `Start-MediSlot.ps1` with the existing infrastructure. Avoid `Restart-AiAssistant-Phase15.ps1` because it copies the previous side-by-side build over this JAR.

The assistant now recognizes additional spelling variants, doctor directory and consultation fee requests, appointment reads and contextual dates. Ambiguous requests can use Gemini tool selection or a restricted category response. A failed named lookup asks for clarification. The safety filter allows conditional wording such as "if you have". The UI accepts text-only answers, keeps send failures in history, shows the beginning of long replies and hides the widget on the assistant route. The intermittent bill symptom has not been reproduced live.

Offline verification passed 28 tests across AiAssistantServiceApplicationTests, KnowledgeIntegrationTests, KnowledgeRetrievalTests and ConversationsTests. The 18 supplied prompts and additional spelling variants ran with mocked dependencies. The cancellation prompt exercised the unavailable-guide fallback. Separate retrieval tests used mocks. Frontend lint, four response checks, the production build and launcher preflight passed. The production index references `frontend/dist/assets/index-bQMlcZGy.js`.

Startup checks on 2026-12-17 confirmed isolated MySQL on 127.0.0.1 port 3307 and a green Qdrant collection with seven 768-dimensional points on port 6333. The application launcher was opened for masked entry of existing secrets. At this checkpoint no application listener or authenticated assistant response was verified. Gemini usage was zero chat and zero embedding calls. No migrations, credential generation or knowledge ingestion ran.

For live verification, use an existing PATIENT session. Open the widget, request bills, then visit `/patient/assistant` and check the same transcript with no launcher. Check doctor identity and consecutive date windows against the directory and slot APIs. Compare appointments and bills to the signed-in patient's pages. Verify a general health answer, a cited cancellation guide, safety replies and ownership restrictions. Count each embedding and chat request separately against the approved eight-call limit. Do not confirm mutations.
