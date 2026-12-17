package com.medislot.appointment.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AppointmentReceipts {
    public record Receipt(String input, String response) { }

    private final JdbcTemplate jdbc;

    public AppointmentReceipts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Receipt lock(String key, String input) {
        // The insert or duplicate-key update holds the receipt row until the transaction ends.
        jdbc.update("""
                INSERT INTO appointment_receipts (receipt_key, request_input) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE receipt_key = appointment_receipts.receipt_key
                """, key, input);
        return jdbc.queryForObject("""
                SELECT request_input, response_json FROM appointment_receipts WHERE receipt_key = ? FOR UPDATE
                """, (row, index) -> new Receipt(row.getString("request_input"), row.getString("response_json")), key);
    }

    public void finish(String key, String response) {
        jdbc.update("UPDATE appointment_receipts SET response_json = ? WHERE receipt_key = ?", response, key);
    }
}
