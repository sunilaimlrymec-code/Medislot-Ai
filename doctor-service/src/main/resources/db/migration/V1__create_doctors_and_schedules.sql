CREATE TABLE doctors (
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    full_name VARCHAR(150) NOT NULL,
    specialization VARCHAR(100) NOT NULL,
    qualification VARCHAR(150) NOT NULL,
    experience_years SMALLINT UNSIGNED NOT NULL,
    consultation_fee DECIMAL(12, 2) NOT NULL,
    description TEXT,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (doctor_id),
    CONSTRAINT uq_doctors_user UNIQUE (user_id),
    CONSTRAINT chk_doctors_fee CHECK (consultation_fee >= 0),
    INDEX ix_doctors_specialization_active (specialization, active),
    INDEX ix_doctors_fee (consultation_fee)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE doctor_schedules (
    schedule_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    doctor_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schedule_date DATE NOT NULL,
    start_time TIME NOT NULL,
    end_time TIME NOT NULL,
    slot_duration_minutes SMALLINT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (schedule_id),
    CONSTRAINT fk_doctor_schedules_doctor FOREIGN KEY (doctor_id) REFERENCES doctors (doctor_id),
    CONSTRAINT chk_doctor_schedules_time_range
        CHECK (start_time >= '00:00:00' AND end_time <= '23:59:59' AND start_time < end_time),
    CONSTRAINT chk_doctor_schedules_duration CHECK (slot_duration_minutes > 0),
    INDEX ix_doctor_schedules_doctor_date_start (doctor_id, schedule_date, start_time)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
