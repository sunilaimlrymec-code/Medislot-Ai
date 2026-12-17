ALTER TABLE appointment_slots ADD COLUMN schedule_retired BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE doctor_slot_publications (
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    revision BIGINT NOT NULL DEFAULT 0,
    command_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    accepted BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
