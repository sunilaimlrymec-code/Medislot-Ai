CREATE TABLE appointment_slots (
    slot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_schedule_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    start_at DATETIME(6) NOT NULL,
    end_at DATETIME(6) NOT NULL,
    slot_status ENUM('AVAILABLE', 'BOOKED', 'BLOCKED') NOT NULL DEFAULT 'AVAILABLE',
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (slot_id),
    CONSTRAINT uq_appointment_slots_doctor_start UNIQUE (doctor_id, start_at),
    CONSTRAINT chk_appointment_slots_time_range CHECK (start_at < end_at),
    INDEX ix_appointment_slots_doctor_status_start (doctor_id, slot_status, start_at),
    INDEX ix_appointment_slots_schedule (source_schedule_id)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE appointments (
    appointment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    patient_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    slot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    consultation_fee DECIMAL(12, 2) NOT NULL,
    appointment_status ENUM('CONFIRMED', 'CANCELLED', 'COMPLETED') NOT NULL DEFAULT 'CONFIRMED',
    booked_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    cancelled_at DATETIME(6),
    -- A cancelled appointment has a NULL key, leaving its slot eligible for rebooking.
    reserved_slot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (CASE WHEN appointment_status <> 'CANCELLED' THEN slot_id ELSE NULL END) STORED,
    PRIMARY KEY (appointment_id),
    CONSTRAINT uq_appointments_reserved_slot UNIQUE (reserved_slot_id),
    CONSTRAINT fk_appointments_slot FOREIGN KEY (slot_id) REFERENCES appointment_slots (slot_id),
    CONSTRAINT chk_appointments_fee CHECK (consultation_fee >= 0),
    CONSTRAINT chk_appointments_cancellation CHECK (
        (appointment_status = 'CANCELLED' AND cancelled_at IS NOT NULL)
        OR (appointment_status <> 'CANCELLED' AND cancelled_at IS NULL)
    ),
    INDEX ix_appointments_slot (slot_id),
    INDEX ix_appointments_patient_booked (patient_id, booked_at),
    INDEX ix_appointments_doctor_booked (doctor_id, booked_at),
    INDEX ix_appointments_status_booked (appointment_status, booked_at)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
