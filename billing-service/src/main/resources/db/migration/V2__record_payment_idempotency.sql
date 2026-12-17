ALTER TABLE bills
    ADD COLUMN payment_key_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT uq_bills_patient_payment_key UNIQUE (patient_id, payment_key_hash);
