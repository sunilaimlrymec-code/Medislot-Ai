import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Read-only JDBC assertions for the Phase 4 verifier. */
class VerifyPhase4 {
    private static final String URL =
            "jdbc:mysql://127.0.0.1:3306/patient_db?sslMode=REQUIRED&connectTimeout=5000&socketTimeout=10000";

    public static void main(String[] args) {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            if (args[0].equals("check")) {
                return;
            }
            try (var connection = DriverManager.getConnection(URL, "medislot_patient",
                    System.getenv("MEDISLOT_VERIFY_PASSWORD"))) {
                connection.setReadOnly(true);
                switch (args[0]) {
                    case "history" -> verifyHistory(connection);
                    case "before" -> {
                        verifyHistory(connection);
                        requireOne(connection, "SELECT COUNT(*) = 0 FROM users WHERE role = 'ADMIN'");
                    }
                    case "after" -> {
                        verifyHistory(connection);
                        verifyAccount(connection, args[1], "PATIENT", args[2], args[3]);
                        verifyAccount(connection, args[4], "ADMIN", args[5], null);
                        verifyAccount(connection, args[6], "DOCTOR", args[7], null);
                        requireOne(connection, "SELECT COUNT(*) = 1 FROM users WHERE role = 'ADMIN'");
                        requireOne(connection, "SELECT COUNT(*) = 0 FROM users WHERE email IN (?, ?, ?, ?)",
                                args[8], args[9], args[10], args[11]);
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
        } catch (SQLException error) {
            System.err.printf("JDBC check failed (MySQL error %d).%n", error.getErrorCode());
            System.exit(1);
        } catch (Exception error) {
            System.err.println("Verifier assertion or JDBC driver check failed.");
            System.exit(1);
        }
    }

    private static void verifyHistory(Connection connection) throws SQLException {
        requireOne(connection, """
                SELECT COUNT(*) = 1 AND SUM(version = '1' AND success = 1) = 1
                FROM flyway_schema_history
                """);
    }

    private static void verifyAccount(Connection connection, String email, String role, String userId,
                                      String patientId) throws SQLException {
        requireOne(connection, """
                SELECT COUNT(*) = 1 FROM users u LEFT JOIN patients p ON p.user_id = u.user_id
                WHERE u.email = ? AND u.role = ? AND u.user_id = ? AND u.active = 1
                  AND LENGTH(u.password_hash) = 60 AND LEFT(u.password_hash, 7) IN ('$2a$12$', '$2b$12$', '$2y$12$')
                  AND ((? IS NULL AND p.patient_id IS NULL) OR
                       (p.patient_id = ? AND p.full_name = 'Phase 4 Demo Patient'))
                """, email, role, userId, patientId, patientId);
    }

    private static void requireOne(Connection connection, String sql, String... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setString(i + 1, values[i]);
            }
            try (var result = statement.executeQuery()) {
                if (!result.next() || !result.getBoolean(1)) {
                    throw new IllegalStateException();
                }
            }
        }
    }
}
