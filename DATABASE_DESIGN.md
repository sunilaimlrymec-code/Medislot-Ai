# MediSlot AI database design

Phase 3 introduces four MySQL schemas and versioned SQL migrations. Each owner uses its own JDBC connection and its own `flyway_schema_history`. See the [local setup guide](database/README.md) for Workbench, grants, and environment variables.

## Ownership and schema

| Owner | Database and tables | Keys and access patterns |
| --- | --- | --- |
| Patient | `patient_db.users`, `patients` | Case-insensitive unique email, role and active lookup, and a unique local `patients.user_id` foreign key. Users can exist without a patient profile. |
| Doctor | `doctor_db.doctors`, `doctor_schedules` | Unique external account ID, searchable specialization and fee, and a local schedule-to-doctor foreign key. Schedules are indexed by doctor, date and start time. |
| Appointment | `appointment_db.appointment_slots`, `appointments` | Unique doctor and start time for slot definitions, doctor/status/start lookup for availability, and a local appointment-to-slot foreign key. Appointment history is indexed by patient, doctor and status with booking time. |
| Billing | `billing_db.bills` | Unique invoice number and unique external appointment ID. Patient, doctor and payment status indexes include creation time. |

Primary keys use canonical UUID strings stored as ASCII `CHAR(36)`. Generate IDs in the application and preserve the representation across APIs. Database tables use InnoDB and `utf8mb4`. Passwords are represented by the `password_hash` field, which will receive BCrypt hashes from the identity phase. Inactive accounts can be retained for history. Patient phone and birth date are optional.

Audit, booking and slot timestamps use microsecond-precision `DATETIME(6)` interpreted as UTC. Connector/J uses UTC and sets the MySQL session time zone, so database defaults such as `CURRENT_TIMESTAMP(6)` also use UTC on service connections. Hibernate uses UTC for JDBC timestamp operations. Doctor schedules store a calendar date and local times. Resolve schedules using the doctor's explicitly configured scheduling zone in the future logic before materializing UTC appointment slots.

Money uses `DECIMAL(12,2)` and maps to Java `BigDecimal`. This portfolio baseline uses INR for all stored fees and totals. The bill snapshots the consultation fee separately from the total. Its supported payment states are PENDING, PAID and CANCELLED. Simulated payment records the paid timestamp and the winning idempotency key hash on the bill.

Flyway owns DDL. Hibernate runs with `ddl-auto: validate` and open-in-view disabled. Entity-to-table validation will apply once entities are mapped. Add a new versioned migration for later changes and leave applied scripts intact.

## Schedule overlap and booking concurrency

Each schedule row has a valid same-day time range and positive slot duration. For future schedule writes, lock the owning doctor row in a transaction before checking overlaps on the same date. Two half-open time ranges overlap when `existing.start < proposed.end` and `existing.end > proposed.start`. A shared lock protocol across all schedule writers serializes changes for one doctor and permits adjacent windows. Validate that the duration fits and divides the proposed window before publishing slots. Reject schedule changes that invalidate reservations.

Appointment slots support AVAILABLE, BOOKED and BLOCKED. Appointments support CONFIRMED, CANCELLED and COMPLETED. The generated `appointments.reserved_slot_id` is the stored `slot_id` for CONFIRMED and COMPLETED appointments and SQL `NULL` for CANCELLED appointments. MySQL permits multiple `NULL` values in a unique index, so cancelled history remains attached to its slot while at most one non-cancelled appointment can reference that slot. A completed appointment retains its reservation. [MySQL unique indexes](https://dev.mysql.com/doc/refman/8.0/en/create-index.html)

In the booking phase, take a write lock on the slot row and recheck its state and time in the same transaction. Derive the new appointment's doctor from the locked slot, insert the CONFIRMED appointment and mark the slot BOOKED. The unique index protects the database even if a caller bypasses the lock protocol. Translate the relevant uniqueness conflict into HTTP 409. For cancellation, set the appointment status and `cancelled_at` together and release the slot in the same transaction. For a reschedule, lock both slots in a consistent ID order and update the booking and both slot states atomically. A rollback preserves the original reservation. Map the slot's `version` with `@Version` to detect stale writes in flows that use optimistic locking.

Once MySQL verification is approved, use test records in a disposable schema to verify the invariant. Insert a confirmed appointment for a valid slot and check that a second confirmed appointment for it fails. Cancel the first with a timestamp, insert a new confirmed appointment for the same slot, and verify both history rows remain. For a contention test, attempt booking the same slot from two independent transactions and check that only one commits a non-cancelled appointment.

## Future Hibernate mappings

| Local association | Owning side with `@JoinColumn` | Optional inverse side |
| --- | --- | --- |
| User ↔ Patient | `Patient.user` with `@OneToOne` on `user_id`. The unique FK enforces one profile at most. | `User.patient` with `@OneToOne(mappedBy = "user")`. |
| Doctor ↔ DoctorSchedule | `DoctorSchedule.doctor` with `@ManyToOne` on `doctor_id`. | `Doctor.schedules` with `@OneToMany(mappedBy = "doctor")`. |
| AppointmentSlot ↔ Appointment | `Appointment.slot` with `@ManyToOne` on `slot_id`. | `AppointmentSlot.appointments` with `@OneToMany(mappedBy = "slot")`, including cancelled history. |

A unidirectional mapping keeps navigation on one side, such as `Appointment.slot`. A bidirectional mapping adds navigation back through an inverse field or collection. The owning side writes the FK. `@JoinColumn` names its database column, while `mappedBy` names the owning Java field on the other entity. Keep both sides consistent in memory when using bidirectional mappings. Leave the generated reservation column unmapped unless a use case requires reading it.

Use lazy associations where practical. To-many associations are lazy by default. Request lazy loading for to-one associations where needed and verify that Hibernate can defer the load, especially for the inverse one-to-one. Load required relations explicitly in a transaction and map to DTOs there. Cascade settings propagate JPA operations such as PERSIST, MERGE and REMOVE to associated entities. Start with explicit writes and add narrowly scoped cascades when both objects share a lifecycle. Preserve appointment history by avoiding REMOVE or orphan removal on the slot-to-appointment association.

Cross-service IDs such as `doctors.user_id`, `appointment_slots.source_schedule_id`, appointment patient/doctor IDs, and the bill's appointment, doctor and patient IDs are scalar values. The service that owns each external record controls its lifecycle and data access. Use REST to validate or fetch it. Local JPA associations only navigate tables within the service's own persistence context.

## Optional fictional doctor fixtures

Use these records after the identity phase can provision valid DOCTOR users. Seed insertion is deferred because each doctor needs a corresponding user UUID from Patient Service. Keep fixtures opt-in and assign account passwords through the future BCrypt-backed provisioning flow.

| Fictional name | Specialization | Consultation fee (INR) |
| --- | --- | ---: |
| Dr. Riya Avasar | General Physician | 500.00 |
| Dr. Kabir Naveli | Dentist | 700.00 |
| Dr. Tara Veyal | Dermatologist | 900.00 |
| Dr. Neel Aruniya | Cardiologist | 1200.00 |
| Dr. Mira Devran | Orthopedic | 950.00 |
| Dr. Ishan Varoli | Neurologist | 1300.00 |
| Dr. Sana Meravi | Pediatrician | 650.00 |

## Phase 7 billing delivery and payment

Appointment V4 adds delivery acknowledgement and retry timestamps to appointments. Only completed, unacknowledged appointments are eligible. The worker sends the immutable appointment, patient and doctor IDs with the stored fee snapshot. It acknowledges delivery only after Billing commits successfully. A lost reply or restart can resubmit the same input. The existing Appointment Service database owns these delivery timestamps.

Billing V1 already has a unique appointment reference and a unique invoice number. The bill reuses the existing appointment UUID as its bill ID and derives the invoice number from it. Issuance atomically inserts or finds the bill and compares the immutable inputs on retry. The bill's consultation fee and total are equal in this phase. Billing V2 adds a nullable payment key hash, unique per patient for successful payments. A row lock serializes transitions from pending to paid. The timestamp and key hash commit with the status in one transaction.

## Phase 8 Kafka billing delivery

The completion transaction makes the appointment row eligible for delivery by committing its `COMPLETED` status. The worker reads that row after commit and uses the stored snapshot. In REST mode, `bill_delivered_at` records successful Billing acknowledgement. In Kafka mode, it records broker acknowledgement. A send failure leaves the timestamp unset and moves `bill_retry_at` forward. Existing migrations and tables cover both modes.

Kafka delivers at least once. If Appointment stops after broker acknowledgement but before updating its row, it may publish the event again. If Billing stops after its database commit but before its offset commit, it may consume the event again. Both cases use the same appointment UUID and the existing atomic insert and unique constraint. Billing retries a failed offset, so an invalid or conflicting record requires operator attention before its partition progresses. Use a persistent compacted topic to retain the latest completion event for each appointment key through Billing downtime.

Phase 8.2 verified this path with Kafka 4.4.0 in KRaft mode and isolated MySQL on port 3307. The completed appointment retained a retry timestamp during the broker outage and gained a delivery acknowledgement after restart. Billing committed the original and duplicate events at offsets 0 and 1. Its committed next offset was 2, and the database held exactly one row with the original bill ID, INR 800.00 amount and `PENDING` status. [Verification results](database/PHASE-8.2.md)

## Phase 9 appointment proposals

Appointment V5 defines `appointment_proposals`. Its UUID primary key identifies a proposal. Each row binds the authenticated user and patient profile to one operation, the applicable appointment and slot IDs, the destination slot version, UTC expiry and nullable consumption time. Proposal creation reads the relevant rows and reserves nothing. MCP has no database access.

Confirmation takes a pessimistic write lock on the proposal and checks ownership, expiry and unused state. The existing mutation rechecks the original appointment slot and destination version as applicable under the domain locks. Booking and rescheduling reuse the existing receipt logic with a server-derived key in a namespace distinct from manual keys. The proposal consumption, mutation and applicable receipt commit together. On failure they roll back together.

Phase 9.1 applied V5 on isolated MySQL **3307** and verified that V1–V4 checksums and existing row counts matched the preflight. The booking proposal did not reserve a slot. After confirmed booking, rescheduling and cancellation, the database held one new cancelled appointment, three consumed proposals and two completed idempotency receipts. Both slots were available without active reservations. [Phase 9.1 verification record](database/README.md#11-phase-91-live-mcp-verification)
