CREATE TABLE appointment_proposals (
    proposal_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    patient_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    appointment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    original_slot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    destination_slot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    destination_version BIGINT,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6),
    CONSTRAINT chk_appointment_proposal_parameters CHECK (
        (operation = 'BOOK' AND appointment_id IS NULL AND original_slot_id IS NULL AND destination_slot_id IS NOT NULL AND destination_version IS NOT NULL) OR
        (operation = 'CANCEL' AND appointment_id IS NOT NULL AND original_slot_id IS NOT NULL AND destination_slot_id IS NULL AND destination_version IS NULL) OR
        (operation = 'RESCHEDULE' AND appointment_id IS NOT NULL AND original_slot_id IS NOT NULL AND destination_slot_id IS NOT NULL AND destination_version IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
