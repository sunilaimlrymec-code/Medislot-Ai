# Phase 8.2 local Kafka verification

**Complete.** The December 12, 2026 run used isolated MySQL on loopback port 3307, UUID `f0805af8-f4c3-11f1-b4a4-04bf1b742e8b`. The authenticated preflight confirmed Patient V1, Doctor V1–V2, Appointment V1–V4 and Billing V1–V2. The main MySQL instance on port 3306 was untouched.

| Essential check | Verified result |
| --- | --- |
| Booking and completion | Sanjay booked Dr. Shreyas Kulkarni's 18:25–18:30 IST slot. Appointment `62e3b002-e43b-4c9a-a19a-7a76496ae1d0` completed with its INR 800.00 snapshot. |
| Durable outbox and Kafka recovery | Completion committed while Kafka was offline. Delivery stayed unacknowledged with a retry timestamp. Kafka accepted the original event at partition 0, offset 0 after restart. |
| Billing recovery | Billing restarted, consumed the original event and issued one INR 800.00 `PENDING` bill with the appointment UUID as its bill ID. |
| Exact replay and uniqueness | The duplicate was consumed at offset 1. The Billing group's committed next offset was 2. Exactly one bill remained with the same ID, amount and `PENDING` status. |

The persistent local evidence in `.local-kafka/phase-8.2.log` includes the initial producer and authentication failures, the replay guard confirming that no duplicate had been accepted, and the final PASS at 19:00:53 IST. Kafka 4.4.0 console producer help confirms that `--command-property acks=all` replaces the deprecated `--producer-property` form.

Kafka 4.4.0 runs on Java 25 as one combined KRaft broker and controller. The broker listens on `127.0.0.1:9092` and the controller on `127.0.0.1:9093`. The verified Apache distribution, server configuration, data directory and process logs are in the ignored workspace directory `.local-kafka`. Keep the data directory and its `meta.properties` when restarting. The topic `appointment.completed` has one partition, replication factor one and `cleanup.policy=compact`.

To restart an intentionally stopped broker, run from the repository root:

```powershell
$kafka = (Resolve-Path .local-kafka).Path
$distribution = Join-Path $kafka 'kafka_2.13-4.4.0'
& java -Xms512m -Xmx512m "-Dkafka.logs.dir=$kafka" `
    "-Dlog4j2.configurationFile=$distribution/config/log4j2.yaml" `
    -cp "$distribution/libs/*" kafka.Kafka "$kafka/server.properties"
```

## Read-only gate

Run `powershell -NoProfile -File .\database\Verify-Phase82ReadOnly.ps1` from the repository root and enter the existing isolated root password at its masked local prompt. It checks the server UUID, data directory, port and principal through the existing shared-memory guard. It then checks Patient V1, Doctor V1–V2, Appointment V1–V4 and Billing V1–V2, confirms the existing Sanjay and Dr. Shreyas Kulkarni fixture at INR 800.00, and reports future available slots. Results append to `.local-kafka/phase-8.2.log`.

## Request approval together

- Reuse Sanjay as the booking patient, Dr. Shreyas Kulkarni as the assigned doctor and the INR 800.00 consultation fee. Prefer a future existing slot. Present its ID and start and end times in IST and UTC. If a schedule must be published, present its exact date, start, end and five-minute duration. Present the exact booking idempotency key for approval. Request authorization for the application's generated slot and appointment identifiers where applicable, plus replay of the resulting Kafka record. The previous paid appointment `c6231641-a0be-4256-9efa-25823e98d768` is the read-only reference.
- Collect existing scoped Patient, Doctor, Appointment and Billing MySQL passwords, the existing JWT signing key, Doctor identity and publication credentials, and the two fixture login passwords through masked local prompts. The old Billing REST service token is unnecessary in Kafka mode. Check credentials before reserving time for the appointment. If the isolated Patient SQL login specifically fails with error 1045, reuse `Reset-Phase6PatientPassword` in `Verification.Process.ps1` only with separate approval and a user-supplied password entered twice at masked prompts. It checks the isolated UUID and preserves the account's plugin and grants.

## Single live run after approval

1. Start the packaged Patient, Doctor, Appointment, Billing and Gateway applications on loopback, using only the established isolated schemas and scoped credentials on port 3307. Keep Flyway and admin bootstrap disabled. Set Appointment and Billing to Kafka mode at `127.0.0.1:9092`. Enable the Appointment delivery worker and capture service output in files. Record baseline topic offsets and any pending outbox rows.
2. Book the one approved slot through the gateway. Stop Kafka using its owned process, then complete the appointment as the assigned doctor at or after the approved slot end. Record HTTP status, the resulting appointment ID, committed `COMPLETED` state and unset `bill_delivered_at`. Confirm the bill is absent. Stop Billing before restarting Kafka.
3. Restart Kafka with the same configuration and data directory. Allow for the worker's one-minute retry deferral. Confirm broker acknowledgement in the appointment row and inspect the event for the approved UUIDs and INR 800.00 snapshot while Billing remains offline. Restart Billing, confirm its group advances past the event, and confirm a single matching pending bill through a read-only query.
4. Replay the exact approved Kafka key and JSON once. Confirm the Billing group advances again and the same bill remains with its original amount and status. Record timestamps, offsets, HTTP statuses and counts in `.local-kafka/phase-8.2.log`. Keep tokens, passwords, authorization headers and request login bodies out of logs.
