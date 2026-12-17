ALTER TABLE appointments
    ADD COLUMN bill_delivered_at DATETIME(6) NULL,
    ADD COLUMN bill_retry_at DATETIME(6) NULL,
    ADD INDEX ix_appointments_bill_delivery (appointment_status, bill_delivered_at, bill_retry_at, appointment_id);
