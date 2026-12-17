import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.function.Supplier;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.repository.AppointmentSlotRepository;
import org.hibernate.cfg.Configuration;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

/** Standalone read-only probe. Run from an interactive terminal against the isolated copy. */
class ProbePhase5Exists {
    private static final String SLOT = "17aea364-3193-4e96-a157-d9b961dc9a36";
    private static final String HISTORY = "SELECT EXISTS (SELECT 1 FROM appointments WHERE slot_id = ";
    private static final String RESERVATION = HISTORY + "%s AND reserved_slot_id IS NOT NULL)";
    private static final String APPOINTMENT = HISTORY + "%s)";

    public static void main(String[] args) {
        try {
            if (args.length != 2 || System.console() == null) {
                throw new IllegalArgumentException();
            }
            int port = Integer.parseInt(args[0]);
            if (port < 1024 || port > 65535 || port == 3306 || !Path.of(args[1]).isAbsolute()) {
                throw new IllegalArgumentException();
            }
            char[] password = System.console().readPassword("Isolated MySQL root password: ");
            if (password == null || password.length == 0) {
                throw new IllegalArgumentException();
            }
            try {
                String url = "jdbc:mysql://127.0.0.1:" + port
                        + "/appointment_db?sslMode=DISABLED&allowPublicKeyRetrieval=false"
                        + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                        + "&connectTimeout=3000&socketTimeout=5000";
                try (var connection = DriverManager.getConnection(url, "root", new String(password))) {
                    Arrays.fill(password, '\0');
                    verifyTarget(connection, port, Path.of(args[1]));
                    connection.setReadOnly(true);
                    runQueries(connection);
                }
            } finally {
                Arrays.fill(password, '\0');
            }
        } catch (Exception error) {
            failure("Probe setup or JDBC", error);
            System.exit(1);
        }
    }

    private static void verifyTarget(Connection connection, int port, Path expected) throws Exception {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT @@port, @@datadir, @@bind_address, @@super_read_only, @@version, DATABASE()
                     """)) {
            if (!rows.next() || rows.getInt(1) != port
                    || !Path.of(rows.getString(2)).toRealPath().equals(expected.toRealPath())
                    || !"127.0.0.1".equals(rows.getString(3)) || !rows.getBoolean(4)
                    || !"8.0.46".equals(rows.getString(5)) || !"appointment_db".equals(rows.getString(6))) {
                throw new IllegalStateException();
            }
        }
        verifySlot(connection);
        System.out.println("Verified isolated MySQL target and original slot.");
    }

    static void verifySlot(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM appointment_slots WHERE slot_id=?")) {
            statement.setString(1, SLOT);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != 1) {
                    throw new IllegalStateException();
                }
            }
        }
    }

    static void runQueries(Connection connection) throws SQLException {
        jdbc(connection, "hasActiveReservation", RESERVATION.formatted("?"), true);
        jdbc(connection, "hasAppointmentHistory", APPOINTMENT.formatted("?"), true);
        jdbc(connection, "true scalar control", "SELECT EXISTS (SELECT 1)", false);
        hibernateAndRepository(connection);
    }

    private static void jdbc(Connection connection, String label, String sql, boolean slot) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            if (slot) {
                statement.setString(1, SLOT);
            }
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException();
                }
                Object value = rows.getObject(1);
                System.out.printf("JDBC %s: JDBC type %d, Java %s, getBoolean %s%n",
                        label, rows.getMetaData().getColumnType(1), type(value), rows.getBoolean(1));
            }
        }
    }

    private static void hibernateAndRepository(Connection connection) {
        var configuration = new Configuration()
                .addAnnotatedClass(AppointmentSlot.class)
                .setProperty("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .setProperty("hibernate.boot.allow_jdbc_metadata_access", "false")
                .setProperty("hibernate.hbm2ddl.auto", "none")
                .setProperty("hibernate.jdbc.time_zone", "UTC")
                .setProperty("hibernate.show_sql", "false");
        try (var factory = configuration.buildSessionFactory()) {
            hibernate(factory, connection, "hasActiveReservation", RESERVATION);
            hibernate(factory, connection, "hasAppointmentHistory", APPOINTMENT);
            try (var session = factory.withOptions().connection(connection).openSession()) {
                var repository = new JpaRepositoryFactory(session).getRepository(AppointmentSlotRepository.class);
                capture("Spring Data hasActiveReservation", () -> repository.hasActiveReservation(SLOT));
                capture("Spring Data hasAppointmentHistory", () -> repository.hasAppointmentHistory(SLOT));
            }
        }
    }

    private static void hibernate(org.hibernate.SessionFactory factory, Connection connection, String label, String sql) {
        try (var session = factory.withOptions().connection(connection).openSession()) {
            capture("Hibernate " + label, () -> session.createNativeQuery(sql.formatted(":slot"), Object.class)
                    .setParameter("slot", SLOT).getSingleResult());
        }
    }

    private static void capture(String label, Supplier<?> query) {
        try {
            Object result = query.get();
            String value = result instanceof Boolean || result instanceof Number ? " " + result : "";
            System.out.printf("%s: %s%s%n", label, type(result), value);
        } catch (RuntimeException error) {
            failure(label, error);
        }
    }

    private static String type(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    static void failure(String label, Throwable error) {
        System.out.print(label + ":");
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            System.out.print(" " + cause.getClass().getSimpleName());
            if (cause instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.matches("[A-Z0-9]{5}")) {
                    System.out.printf(" SQLState %s MySQL %d", state, sql.getErrorCode());
                }
            }
        }
        System.out.println();
    }
}
