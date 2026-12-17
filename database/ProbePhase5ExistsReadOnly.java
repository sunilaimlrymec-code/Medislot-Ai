import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.slf4j.LoggerFactory;

/** Read-only live target. The isolated target and its guards have their own entry point. */
class ProbePhase5ExistsReadOnly {
    private static final String URL = "jdbc:mysql://127.0.0.1:3306/appointment_db"
            + "?sslMode=REQUIRED&allowPublicKeyRetrieval=false"
            + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
            + "&connectTimeout=5000&socketTimeout=10000&autoReconnect=false";
    private static final String USER = "medislot_appointment";

    public static void main(String[] args) {
        try {
            if (args.length != 0 || System.console() == null) {
                throw new IllegalArgumentException();
            }
            ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(Level.OFF);
            char[] password = System.console().readPassword("Existing medislot_appointment password: ");
            if (password == null || password.length == 0) {
                throw new IllegalArgumentException();
            }
            try {
                try (var connection = DriverManager.getConnection(URL, USER, new String(password))) {
                    Arrays.fill(password, '\0');
                    inspect(connection, verified -> {
                        ProbePhase5Exists.verifySlot(verified);
                        ProbePhase5Exists.runQueries(verified);
                    });
                }
            } finally {
                Arrays.fill(password, '\0');
            }
        } catch (Exception error) {
            ProbePhase5Exists.failure("Read-only probe stopped", error);
            System.exit(1);
        }
    }

    @FunctionalInterface
    interface Queries {
        void run(Connection connection) throws SQLException;
    }

    static void inspect(Connection connection, Queries queries) throws SQLException {
        connection.setReadOnly(true);
        connection.setAutoCommit(false);
        try {
            try (var statement = connection.createStatement()) {
                statement.execute("START TRANSACTION READ ONLY");
            }
            verifyTarget(connection);
            System.out.println("Verified TLS connection to the scoped Appointment account in a read-only transaction.");
            queries.run(connection);
        } finally {
            connection.rollback();
        }
    }

    private static void verifyTarget(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT @@port, CURRENT_USER(), DATABASE(), @@version")) {
            if (!rows.next() || rows.getInt(1) != 3306 || !(USER + "@localhost").equals(rows.getString(2))
                    || !"appointment_db".equals(rows.getString(3)) || !"8.0.46".equals(rows.getString(4))) {
                throw new IllegalStateException();
            }
        }
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
            if (!rows.next() || rows.getString(2) == null || rows.getString(2).isBlank()) {
                throw new IllegalStateException();
            }
        }
    }
}
