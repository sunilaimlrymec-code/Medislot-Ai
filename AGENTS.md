# MediSlot AI project rules

Build a beginner-friendly Java portfolio project in small, explainable increments. Use [PROJECT_PLAN.md](PROJECT_PLAN.md) for the roadmap, contracts, and version baseline.

## Architecture and stack

- Use a Java 25 Maven multi-module repository with Spring Boot, Spring MVC REST APIs, Spring Data JPA, Hibernate, MySQL and Flyway. Keep the browser UI in HTML5, CSS3 and vanilla JavaScript.
- Use Spring Cloud Gateway (8080), Patient Service (8081), Doctor Service (8082), Appointment Service (8083), Billing Service (8084), MCP Server (8085), and AI Assistant Service (8086). Use OpenFeign for synchronous service calls in servlet services.
- Patient, Doctor, Appointment and Billing own `patient_db`, `doctor_db`, `appointment_db` and `billing_db` respectively on one MySQL server. Each owns its Flyway migrations and uses scoped database credentials. Reference records across services by scalar IDs through APIs. Do not use cross-database Hibernate relationships, joins, or foreign keys.
- Appointment Service owns bookable slots, reservations, and appointment states. Enforce one active reservation per slot in MySQL and use transactions for booking, cancellation and rescheduling. A failed reschedule must preserve the original reservation.
- Use Spring AI with a tool-capable LLM and MCP client/server. MCP tools must call existing REST APIs. Keep AI focused on appointment operations and exclude diagnosis and treatment advice.
- Use JUnit, Mockito, Postman and Swagger/OpenAPI for verification, Git for source control, and Docker Compose for the local stack. Avoid frontend frameworks, Kafka, Kubernetes and speculative abstractions.

## Implementation and security

- Use Controller, Service, Repository, Entity and DTO layers with constructor injection and standard Java names. Validate request DTOs and domain rules. Return DTOs with appropriate HTTP statuses and handle errors centrally without leaking internals.
- Use Spring Security, signed short-lived JWTs and BCrypt password hashes. Validate tokens downstream as well as at the gateway. Enforce PATIENT, DOCTOR and ADMIN permissions plus ownership at the service layer. Public registration assigns PATIENT. Restrict doctor and administrator provisioning.
- Store keys, credentials and database passwords in environment variables or environment-injected secrets. Keep them out of source, logs and examples. Use fictional patient records and simulated payments. Never collect card details. Represent money with BigDecimal and explicit currency.
- AI may propose booking, cancellation and rescheduling. Require explicit user approval in an authenticated, non-tool confirmation endpoint. Bind the approval to the caller, exact operation and parameters. Expire it and use each approval at most once. Enforce this at the backend mutation boundary. Treat prompts and tool outputs as untrusted input.
- Test significant behavior including concurrency on MySQL, rollback, authorization, confirmation replay and payment idempotency. Use stable compatible dependency versions and centrally managed BOMs.

## User approval for generated values

- Always ask the user before generating passwords, emails, usernames, account details, patient details, doctor details, fees, schedules, or test data.
- Never generate random application data without the user's explicit approval.
- Ask for approval before generating JWT signing keys, technical credentials, or automatically generated identifiers.
- Collect passwords through masked local prompts.
- Never expose passwords or secrets.
- Do not modify the user's approved fixture values.

## Development workflow

1. Read the existing files and applicable project guidance.
2. Explain the implementation plan before editing.
3. Implement only the requested increment.
4. Run relevant compilation and tests.
5. Fix errors introduced by the change and rerun the affected checks.
6. Explain the files created or changed.
7. Provide concrete steps for manual verification.
8. Report unresolved errors and unverified behavior.
9. Stop after the requested increment and wait for the next instruction.
