CREATE TABLE appointment_receipts (
    receipt_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    request_input VARCHAR(90) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    response_json JSON
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
