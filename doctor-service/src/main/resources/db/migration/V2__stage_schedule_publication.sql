ALTER TABLE doctors ADD COLUMN schedule_revision BIGINT NOT NULL DEFAULT 0;

ALTER TABLE doctor_schedules
    ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN time_zone VARCHAR(64) NOT NULL DEFAULT 'UTC',
    ADD COLUMN starts_at DATETIME(6),
    ADD COLUMN ends_at DATETIME(6);

-- V1 stored date and times without a zone. Interpret any legacy rows as UTC.
UPDATE doctor_schedules
SET starts_at = TIMESTAMP(schedule_date, start_time), ends_at = TIMESTAMP(schedule_date, end_time);

ALTER TABLE doctor_schedules
    MODIFY starts_at DATETIME(6) NOT NULL,
    MODIFY ends_at DATETIME(6) NOT NULL,
    ADD INDEX ix_doctor_schedules_overlap (doctor_id, active, starts_at);

CREATE TABLE pending_schedule_changes (
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    command_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    schedule_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schedule_date DATE NOT NULL,
    start_time TIME NOT NULL,
    end_time TIME NOT NULL,
    slot_duration_minutes SMALLINT UNSIGNED NOT NULL,
    active BOOLEAN NOT NULL,
    time_zone VARCHAR(64) NOT NULL,
    starts_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_pending_schedule_doctor FOREIGN KEY (doctor_id) REFERENCES doctors (doctor_id)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
