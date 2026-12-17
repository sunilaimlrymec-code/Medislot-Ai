# MediSlot AI implementation plan

## Version baseline

| Component | Version | Official compatibility evidence |
| --- | --- | --- |
| Java | 25 | [Spring Boot system requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html) include Java 25. |
| Spring Boot | 4.2.0 | [GA announcement](https://spring.io/blog/2026/11/19/spring-boot-4-2-0-available-now/) |
| Spring Cloud | 2026.0.0 | [Release train reference](https://docs.spring.io/spring-cloud-release/reference/) specifies Boot 4.2.0 and lists Gateway and OpenFeign. |
| Spring AI | 2.1.0 | [GA announcement](https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/) identifies Boot 4.2 as its baseline. |

The root POM inherits Spring Boot's dependency and plugin management and imports the Spring Cloud and Spring AI BOMs. All three pinned artifacts are published in Maven Central. Maven 3.10.1 uses JDK 25.0.2 in this environment and compiles with `--release 25`. MCP and the Assistant use the managed Spring AI version.

## Service boundaries and database ownership

One MySQL instance hosts four databases. Give each owning service a database-scoped account and its own Flyway history. Manage schema changes with Flyway and use Hibernate schema validation. Cross-service references are scalar IDs with API-level validation. Relationships and foreign keys stay inside the owning database.

| Module | Port | Database | Owned data and responsibility |
| --- | ---: | --- | --- |
| api-gateway | 8080 | None | Browser entry point, static frontend, routing and initial JWT checks |
| patient-service | 8081 | patient_db | Login accounts for all roles, BCrypt hashes, account status and patient profiles |
| doctor-service | 8082 | doctor_db | Doctor profiles, specializations and scheduling rules |
| appointment-service | 8083 | appointment_db | Bookable slots, active reservations, appointment history and AI operation confirmations |
| billing-service | 8084 | billing_db | Consultation bills and simulated payment attempts |
| mcp-server | 8085 | None | Typed MCP tools calling established REST endpoints |
| ai-assistant-service | 8086 | None | Chat endpoint, LLM integration and authenticated MCP client |

Doctor Service owns the doctor's availability rules. Appointment Service materializes them as canonical, bookable slots. Start with aligned, fixed-length slots and a unique constraint on doctor ID and slot start. Reject schedule changes that would invalidate an active booking. The availability read is advisory, and the write rechecks the slot inside a transaction.

Lock the slot row before booking, then verify its availability and insert the appointment in the same transaction. A generated unique reservation key in `appointments` enforces at most one non-cancelled appointment per slot. Cancelling releases the key while preserving history. Rescheduling locks both slots in consistent ID order and moves the reservation atomically. Return **409** for contention or invalid state transitions. Scope book and reschedule retries to the caller and a request idempotency key, and reject reuse with different input. See [DATABASE_DESIGN.md](DATABASE_DESIGN.md) for the schema and transaction design.

## Repository layout

```text
medislot-Ai/
  .cursor/rules/medislot.mdc
  AGENTS.md
  PROJECT_PLAN.md
  README.md
  DATABASE_DESIGN.md
  database/
    init.sql
    README.md
    Verify-MySql.ps1
    VerifyMySql.java
  .gitignore
  .env.example
  .mvn/wrapper/maven-wrapper.properties
  mvnw
  mvnw.cmd
  pom.xml
  api-gateway/
  patient-service/
  doctor-service/
  appointment-service/
  billing-service/
  mcp-server/
  ai-assistant-service/
  frontend/
    README.md
```

Each Maven module has its own POM, `src/main/java`, `src/main/resources` and `src/test/java`. Use `com.medislot.<service>` packages with `controller`, `service`, `repository`, `entity`, `dto`, `config` and `exception` where needed. Only database owners have `src/main/resources/db/migration`. Keep API DTOs and persistence entities within their service. The [database setup guide](database/README.md) covers initialization and credentials.

## Foundation commands and scope

Run `.\mvnw.cmd clean verify` or `mvn clean verify` from the root to compile, run the HTTP health tests and package all seven JARs. The Maven Wrapper pins Maven 3.10.1. Start a service with `mvn -pl <module> spring-boot:run` and request `http://localhost:<port>/actuator/health` using the module and port in the service table above. The [README](README.md#start-services-individually) lists every command and URL.

All seven applications expose health. Gateway routes identity requests to Patient Service and directory and schedule requests to Doctor Service. The automated suite runs without MySQL. The read-only verification confirmed Doctor and Appointment V2. See the [database setup guide](database/README.md#8-phase-5-migration-and-local-setup) before starting those services against the local database.

Foundation verification passed on JDK 25.0.2 with release target 25. Maven packaged all seven services and passed seven HTTP tests. Each packaged service independently returned HTTP 200 with `{"status":"UP"}` on its configured port. No port conflicts were found, and all temporary services were stopped.

## Implementation phases

| Phase | Scope | Completion check |
| --- | --- | --- |
| 1. Planning | Document project rules, environment, service boundaries and proposed contracts. | Complete. |
| 2. Foundation | Initialize Git, the Maven reactor, seven Spring Boot entry points, Actuator health tests and the frontend placeholder. | Complete. |
| 3. Persistence foundation | Add MySQL provisioning, database-owned migrations, JPA, Flyway and mapping design for the four owners. | Complete. All four Flyway V1 histories and schema definitions were verified against local MySQL. |
| 3.1. Live MySQL verification | Check schema-scoped logins, apply Flyway after explicit approval, inspect schema metadata, verify duplicate booking and rebooking with rollback, and check all seven health endpoints. | Complete. Four TLS logins and grant checks, four migration and schema checks, seven health endpoints, and the reservation rollback check passed. The verifier stopped its temporary services and confirmed ports 8080–8086 were free. |
| 4. Identity | Patient registration, BCrypt-backed login, profile access, opt-in first admin, admin-only doctor login provisioning and stateless JWT validation in the Gateway and Patient Service. Uses the existing V1 schema. | Complete. Maven clean verify passed all 27 tests, including seven health smoke tests. See the [startup and Postman examples](README.md#phase-4-identity). |
| 4.1. Live identity verification | Verify MySQL connectivity, Hibernate schema validation, BCrypt storage, JWT validation and role enforcement through Gateway and directly against Patient Service. | Complete. All 39 reported live checks passed. Flyway V1 remained intact. Rollback after a forced profile-insert failure remains unverified. See the [live results](README.md#phase-41-live-results). |
| 5. Doctor directory | Paginated specialization search, doctor-owned clinical profiles and dated schedule management with idempotent UTC slot publication to Appointment Service. | Complete. The final Maven clean verify passed 56 tests across all seven service modules. See the [Phase 5 endpoints and Postman examples](README.md#phase-5-doctor-service). |
| 5.1. Live doctor and slot publication verification | Verify the Doctor and Appointment V2 schemas, JWT and ownership enforcement, concurrent schedule edits and slot publication against local MySQL. | Complete. The final live report recorded 82 passing checks and zero failures. Guarded shortening recovery, outage restoration, soft deactivation and concurrent overlap prevention advanced Doctor and Appointment to revision 5 with no pending command. MySQL clock fields, migration history and scoped grants passed. Final Maven clean verify passed 56 tests. See the [runbook and deferred integration tests](database/PHASE-5.1.md). |
| 6. Appointments | Implement slot reads, booking, cancellation, rescheduling, doctor completion and admin oversight. | Complete. See the [Phase 6 API and verification notes](README.md#phase-6-appointments). |
| 6.1. Essential live appointment verification | Exercise booking, duplicate and concurrent booking prevention, cancellation, rescheduling, idempotency, and role and ownership enforcement. | Complete. Maven reported BUILD SUCCESS with 1 test, 0 failures, 0 errors and 0 skipped. Final state showed three new cancelled appointments, four durable receipts and both slots released. Appointment V3 was verified on isolated MySQL port 3307. The main instance on 3306 did not receive V3 during this run. Assigned-doctor completion timing and advanced fault-injection tests are deferred. [Verification record](database/README.md#9-phase-61-live-appointment-verification) |
| 7. Billing | Create a bill from a completed appointment, snapshot the fee, and implement a simulated payment. Use a unique appointment ID to deduplicate bill creation. Retry bill issuance safely after completion commits. | Implemented. See Phase 7.1 for the isolated verification results and remaining live evidence. |
| 7.1. Live Billing verification | Verify the completion timing gate, delivery recovery, fee snapshot, bill ownership, and concurrent simulated payment. | Essential verification complete. Isolated MySQL confirmed one paid INR 800 bill. Live API checks passed for access, duplicate issuance and payment replay. All 12 targeted automated tests passed. The original concurrent payment race and intermediate outage retry remain unverified live. [Verification results](database/README.md#10-phase-7-isolated-billing-verification-plan) |
| 8. Kafka billing delivery | Publish `appointment.completed` from the existing Appointment outbox and issue bills through the existing Billing transaction. Use Spring Kafka 4.2.0 and Kafka clients 4.4.0 from the Boot BOM. | Complete. Both modules packaged and all seven targeted delivery tests passed. |
| 8.2. Live Kafka verification | Verify outbox retention, Kafka publication and Billing recovery, fee snapshot and duplicate handling on isolated MySQL. | Complete. Kafka 4.4.0 KRaft on 9092 and isolated MySQL on 3307. The original event at offset 0 and exact replay at offset 1 left Billing at committed next offset 2 with one unchanged INR 800.00 pending bill. [Verification results](database/PHASE-8.2.md) |
| 9. MCP Server | Expose seven authenticated tools over stateless Streamable HTTP. Appointment Service owns one-time proposals and confirmation. | Complete. Gateway, Appointment and MCP packaged successfully and all 15 selected automated tests passed. |
| 9.1. Live MCP verification | Verify tool calls, explicit confirmation, ownership, replay protection and reservation consistency on isolated MySQL. | Complete. V5 and all seven tools verified on the isolated stack. One cancelled appointment, three consumed proposals, two completed receipts and both slots released. [Verification results](database/README.md#11-phase-91-live-mcp-verification) |
| 10. AI Assistant | Integrate Gemini 3.1 Flash-Lite through Spring AI ChatClient. Route the assistant's seven tools through authenticated MCP and return structured proposals for user confirmation. | Complete. Assistant and Gateway packaged successfully and all 10 focused tests passed. |
| 10.1. Live Gemini and MCP verification | Verify live tool selection, conversation isolation and explicit Gateway confirmation on isolated MySQL. | Complete. Verified booking, rescheduling and cancellation, with both slots released. [Verification results](README.md#phase-101-live-gemini-and-mcp-verification) |
| 11. React frontend development | Build role-specific pages, account and appointment management, and basic counts from service APIs. | Complete. Phase 12 awaits approval. |
| 11.1. React frontend foundation | Add the standalone Vite app, public pages, theme, reusable UI, dashboard shell, role route guards, and Gateway client configuration. | Complete. Dependency installation, ESLint, production build, Vite startup, and headless Chrome checks passed. [Frontend verification](frontend/README.md#verification) |
| 11.2. Frontend authentication | Integrate login and patient registration with Gateway, memory-only JWT sessions, expiry, and protected role dashboards. | Complete. Lint, build, and browser checks passed. Four live patient and doctor sign-ins verified Gateway forwarding, role guards, logout, refresh, and expiry on isolated MySQL 3307. Live admin sign-in is deferred to Phase 11.6. [Frontend verification](frontend/README.md#verification) |
| 11.3. Patient dashboard and doctor discovery | Add the read-only patient profile, paginated appointment overview, doctor directory and details, and date-based IST slot discovery. | Complete. Lint, build, and offline Chrome checks passed. Live React verification on isolated MySQL 3307 used one Sanjay JWT and confirmed patient-owned history, Cardiology filtering, both IST slots, and role restrictions. [Frontend verification](frontend/README.md#verification) |
| 11.4. Appointment booking and management | Add confirmation dialogs for booking, same-doctor rescheduling, and cancellation, with memory-only idempotency keys and history reconciliation. | Complete as of December 13, 2026 at 13:12:30 IST. ESLint, build, offline browser checks, and exactly three live React mutations passed. One Sanjay JWT and two browser-generated keys produced one cancelled INR 800 appointment, `62852f42-e7bd-4187-9db7-7d76babaf986`, and two completed receipts. The appointment ID stayed the same and both slots were released. Guarded Patient credential recovery preserved grants, Chrome reported zero console errors, and all temporary services stopped. [Verification results](frontend/README.md#verification) · [Live log](database/phase-11.4-live.log) |
| 11.5. Doctor dashboard and schedule management | Resolve the signed-in doctor's profile, manage profile and availability, track publication, and review or complete assigned appointments. | Complete. Five live React mutations passed on isolated MySQL 3307. The INR 800 fee was restored, one temporary schedule and two slots were retired, and three accepted publications synchronized at revision 10. The original schedule and eight appointments were preserved. Live appointment completion is deferred because none was eligible. [Verification results](frontend/README.md#verification) · [Live log](database/phase-11.5-live.log) |
| 11.6. Admin dashboard | Add supported platform totals, Doctor account provisioning and directory, appointment monitoring, and read-only billing. | Complete on December 13, 2026 at 19:25:03 IST. Live sign-in returned HTTP 200, and the dashboard, directory, appointments, billing, and role restrictions passed with zero mutation requests. Admin mutation forms passed offline checks. [Verification](frontend/README.md#verification) · [Passing continuation](database/phase-11.6-live-continuation.log) |
| 11.7. Billing and simulated payments | Add Patient bill history and details, explicit simulated payment confirmation, and same-key retry after an uncertain response using the existing Billing API. | Complete. Offline Chrome verification and one approved live simulated payment through Gateway passed. [Patient billing](frontend/README.md#patient-bills-and-simulated-payments) |
| 11.8. AI chatbot integration | Add the Patient assistant, structured MCP results, and explicit Gateway proposal confirmation. | Complete at 20:36:07 IST on December 13, 2026. Two live Gemini and MCP turns verified Cardiology discovery, conversation continuity, INR 800 and both December 27 IST windows. Application records were unchanged. [Live log](database/phase-11.8-live.log) |
| 11.9. Frontend integration testing | Verify cross-role navigation, feature entry points, responsive layouts, and frontend security with focused offline regression and prior live evidence. | Complete. ESLint, production build, and offline Chrome regression passed. Prior live evidence covers JWT expiry and approved operations. [Offline log](database/phase-11.9-offline.log) |
| 12. Final integration and deployment | Launch the existing isolated stack through centralized Windows scripts, review service configuration, and prepare a full-system smoke plan. | Local launch scripts, Maven clean verify, production frontend build and artifact preflight passed. Full-system live smoke and external deployment remain pending. [Local launch and smoke plan](README.md#phase-12-local-launch) |
| 13.1. Floating Patient assistant | Reuse the AI Assistant in a responsive doctor widget across Patient pages. | Implemented. Both views share in-memory history and confirmation guards until logout. |
| 13.2. Patient billing in chat | Add read-only bill history and detail tools, shared INR/IST cards and local routing. | Implemented. Billing enforces ownership and filters before pagination. Payments stay on the Billing page. |
| 14.1. Optional RAG infrastructure | Prepare read-only retrieval inside AI Assistant using Spring AI 2.1.0, Gemini Embedding 2 and local Qdrant. | Complete. Verified Docker Desktop on WSL 2, Qdrant 1.18.3 on loopback, persistent storage and the empty 768-dimensional cosine collection. Retrieval remains off by default. See [local setup](README.md#phase-141---optional-local-retrieval). |
| 14.2. Patient knowledge guides | Index seven reviewed guides with stable IDs and cite verified passages in both chat views. | Seven live vectors verified with zero missing chunks. Offline routing, duplicate prevention and citation checks passed. [Import and configuration](README.md#phase-142---patient-knowledge-guides) |
| 15. Hybrid RAG + MCP and healthcare conversation | Route general healthcare education to Gemini, MediSlot guidance to RAG, and live patient data to MCP; keep emergency, diagnosis, prescription, ownership and explicit confirmation safeguards. | In progress (2026-12-17). All 28 focused offline tests passed, including the 18 requested prompts and spelling variants. Frontend lint, four response checks, production build and launcher preflight passed. Verified the executable standard JAR and frontend bundle on disk. Isolated MySQL started and Qdrant reported seven existing vectors. No Gemini calls used. Live patient routing, citations, ownership, continuity and bill visibility remain pending. See [checkpoint](README.md#phase-15-checkpoint-on-2026-12-17). |

## Initial API contracts

These are proposed contracts. Browser routes use the gateway prefix `/api/v1`. Use JSON, UUIDs for business IDs, UTC ISO-8601 timestamps, and explicit time zone inputs for schedule rules. Validate lengths, enums and date ranges. Collection endpoints use `page` and `size` with bounded sizes and return `items`, `page`, `size` and `totalElements`. Use Problem Details with a stable application `code` and optional field errors. Typical errors are **400** invalid input, **401** invalid or missing credentials, **403** forbidden action, **404** missing or intentionally concealed resource, and **409** state conflict.

| Method and path | Access | Request and success response |
| --- | --- | --- |
| POST /auth/register | Public | `email, password, displayName` → **201** account and profile summary with PATIENT role |
| POST /auth/login | Public | `email, password` → **200** `accessToken, tokenType, expiresIn` |
| GET /patients/me | Patient | **200** own profile |
| POST /admin/doctor-accounts | Admin | `email, password` → **201** DOCTOR login account summary. Doctor profiles are created in a later phase. |
| GET /doctors?specialization=... | Authenticated | **200** paged doctor summaries |
| GET /doctors/{doctorId} | Authenticated | **200** doctor details and consultation fee |
| POST /doctors | Active DOCTOR | Clinical profile fields → **201** profile owned by the JWT subject |
| PATCH /doctors/{doctorId} | Owning active DOCTOR | Supplied profile fields → **200** updated profile |
| GET /doctors/{doctorId}/schedule | Owning active DOCTOR | **200** approved dated windows |
| POST /doctors/{doctorId}/schedule | Owning active DOCTOR | `date, startTime, endTime, timeZone, slotDurationMinutes` → **201** published window or **202** pending |
| PUT /doctors/{doctorId}/schedule/{scheduleId} | Owning active DOCTOR | Replacement dated window → **200** published window or **202** pending |
| DELETE /doctors/{doctorId}/schedule/{scheduleId} | Owning active DOCTOR | **200** soft deactivation or **202** pending |
| POST /doctors/{doctorId}/schedule/publication | Owning active DOCTOR | **200** publication completed or **202** still pending |
| GET /slots?doctorId=...&from=...&to=... | Authenticated | **200** paged available slots with IDs and UTC boundaries |
| POST /appointments | Patient | `slotId` and `Idempotency-Key` header → **201** appointment |
| GET /appointments | Authenticated | **200** paged own, assigned or platform appointments based on role |
| POST /appointments/{id}/cancel | Owning patient or admin | **200** cancelled appointment |
| POST /appointments/{id}/reschedule | Owning patient or admin | `slotId` and `Idempotency-Key` header → **200** updated appointment |
| POST /appointment-proposals/{id}/confirm | Proposing active patient | Explicit user action with an authenticated POST → **200** appointment summary |
| POST /appointments/{id}/complete | Assigned doctor | **200** completed appointment |
| GET /bills | Patient | **200** paged own bills |
| GET /admin/bills | Admin | **200** paged platform bills |
| GET /bills/{billId} | Owning patient or admin | **200** bill including `appointmentId, amount, currency, status` |
| POST /bills/{billId}/payments | Owning patient | `Idempotency-Key` header → **201** simulated payment receipt. No card data. |
| POST /admin/doctors | Admin | Provision doctor account and profile → **201** doctor summary |
| GET /admin/users | Admin | Optional role filter → **200** paged account summaries |
| PATCH /admin/users/{id}/status | Admin | `status` → **200** updated account summary |
| GET /admin/statistics | Admin | **200** counts for patients, doctors and appointments by status |
| POST /assistant/messages | Patient | `message`, optional `conversationId` → **200** conversation ID, display message, status and applicable typed results or proposal |

Appointment responses include `id, patientId, doctorId, slotId, startsAt, endsAt, status`. Initial appointment states are CONFIRMED, CANCELLED and COMPLETED. BOOKED is a slot state. A reschedule keeps the appointment ID and changes its slot. Store INR amounts as MySQL DECIMAL and Java BigDecimal. Serialize them as decimal strings with the ISO currency code INR.

### Internal calls and AI confirmation

- Use configured internal base URLs and OpenFeign clients with timeouts. Expose internal routes only to authenticated services and exclude them from public gateway routing. Authenticate service-only requests separately from user-initiated requests. Preserve and validate caller identity for user-scoped work.
- Doctor Service verifies the caller's current doctor account with Patient Service using the original JWT and a separate service credential. It stages a dated, aligned schedule window and publishes UTC slot inputs to `PUT /internal/v1/doctors/{doctorId}/schedule-publications`. Appointment Service authenticates the service credential, serializes publication per doctor and records the decision by revision and command UUID. A retry of the current command returns the stored decision. Doctor Service adopts a proposed window only once Appointment Service accepts it. Appointment Service delivers completed appointments to Billing Service using the stored fee and an independent service bearer token. Completed appointment rows remain eligible for delivery until Billing acknowledges them.
- MCP read tools are `search_doctors`, `get_available_slots`, `get_doctor_details` and `get_my_appointments`. They call existing Doctor and Appointment REST APIs with the verified caller's JWT. The history tool is patient-only and omits patient IDs.
- The `book_appointment`, `cancel_appointment` and `reschedule_appointment` tools create proposals at Appointment Service's private endpoint. This requires the active patient's JWT and a proposal-only MCP service credential. Each proposal records the authenticated account and patient profile, operation, exact IDs, relevant slot state and expiry.
- The future browser renders the operation summary with a user-controlled confirmation action. Gateway routes that authenticated POST to Appointment Service. Confirmation is outside the MCP tool set. Appointment Service locks the proposal, verifies ownership, expiry and unused status, and rechecks appointment and slot state under the existing locks. The successful mutation and consumption commit in the same transaction.
- Manual appointment routes keep their current contracts. The MCP Feign clients expose read and proposal calls only. The proposal credential grants access only to the private proposal route when accompanied by a valid patient JWT.
- Assistant routes one model-selected operation per turn through the existing seven MCP tools. Only scheduling vocabulary and opaque references enter the provider prompt. Server-side response assembly uses validated MCP data. Each MCP invocation uses a fresh synchronous client scoped to the current JWT. Conversation context is bounded and held in memory per authenticated patient.
