import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** One-time local recovery for the explicitly approved existing account. */
class RecoverPhase5Admin {
    private static final String EMAIL = "phase4-admin-b7690a82993646f1a78302e488b193ba@example.test";
    private static final String CUSTOM_EMAIL = "admin@gmail.com";
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/patient_db?sslMode=REQUIRED"
            + "&connectTimeout=5000&socketTimeout=10000";

    public static void main(String[] args) {
        try {
            var encoder = new BCryptPasswordEncoder(12);
            Class.forName("com.mysql.cj.jdbc.Driver");
            if (args[0].equals("check")) {
                String hash = encoder.encode("offline test only");
                if (!hash.startsWith("$2a$12$") || !encoder.matches("offline test only", hash)) {
                    throw new IllegalStateException();
                }
                return;
            }
            try (var connection = DriverManager.getConnection(URL, "medislot_patient",
                    System.getenv("PHASE5_RECOVERY_DB_PASSWORD"))) {
                if (args[0].equals("inspect") || args[0].equals("inspect-customization")) {
                    connection.setReadOnly(true);
                    String id = accountId(connection, EMAIL, false);
                    if (args[0].equals("inspect-customization")) {
                        requireUnusedEmail(connection, CUSTOM_EMAIL);
                    }
                    System.out.println(id);
                } else if (args[0].equals("reset") || args[0].equals("customize")) {
                    String password = System.getenv("PHASE5_RECOVERY_NEW_PASSWORD");
                    if (password == null || password.isBlank() || password.length() < 12
                            || password.getBytes(StandardCharsets.UTF_8).length > 72) {
                        throw new IllegalArgumentException();
                    }
                    String target = args[0].equals("customize") ? CUSTOM_EMAIL : EMAIL;
                    reset(connection, args[1], target, encoder.encode(password));
                    System.out.println("COMMITTED");
                } else {
                    throw new IllegalArgumentException();
                }
            }
        } catch (EmailInUseException error) {
            System.exit(2);
        } catch (Exception error) {
            System.err.println("Account check or recovery did not complete.");
            System.exit(1);
        }
    }

    private static String accountId(Connection connection, String email, boolean lock) throws SQLException {
        String sql = """
                SELECT user_id, email, role, active FROM users WHERE email=?
                """ + (lock ? " FOR UPDATE" : "");
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, email);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || !email.equals(rows.getString("email"))
                        || !"ADMIN".equals(rows.getString("role")) || !rows.getBoolean("active")) {
                    throw new IllegalStateException();
                }
                String id = UUID.fromString(rows.getString("user_id")).toString();
                if (rows.next()) { throw new IllegalStateException(); }
                return id;
            }
        }
    }

    private static void requireUnusedEmail(Connection connection, String email) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM users WHERE email=?")) {
            statement.setString(1, email);
            try (var rows = statement.executeQuery()) {
                if (rows.next()) { throw new EmailInUseException(); }
            }
        }
    }

    private static void reset(Connection connection, String expectedId, String target, String hash) throws SQLException {
        connection.setAutoCommit(false);
        try {
            if (!expectedId.equals(accountId(connection, EMAIL, true))) {
                throw new IllegalStateException();
            }
            if (!EMAIL.equals(target)) {
                requireUnusedEmail(connection, target);
            }
            try (var statement = connection.prepareStatement("""
                    UPDATE users SET password_hash=?, email=?
                    WHERE user_id=? AND email=? AND role='ADMIN' AND active=1
                    """)) {
                statement.setString(1, hash);
                statement.setString(2, target);
                statement.setString(3, expectedId);
                statement.setString(4, EMAIL);
                if (statement.executeUpdate() != 1 || !expectedId.equals(accountId(connection, target, false))) {
                    throw new IllegalStateException();
                }
            }
            connection.commit();
        } catch (Exception error) {
            connection.rollback();
            throw error;
        }
    }

    private static class EmailInUseException extends IllegalStateException { }
}
