import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;

/** Local JDBC checks. Output contains only verifier diagnostics and fictional identifiers. */
class VerifyPhase5 {
    private static final Set<String> OWNERS = Set.of("patient", "doctor", "appointment");
    private static final String TZ = "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";

    public static void main(String[] args) {
        try {
            LocalDate scheduleDate = validateArguments(args);
            String mode = args[0];
            if (mode.equals("window")) {
                printWindow(args);
                return;
            }
            Class.forName("com.mysql.cj.jdbc.Driver");
            if (mode.equals("check")) {
                return;
            }
            String owner = args[1];
            try (var connection = DriverManager.getConnection(url(owner), "medislot_" + owner,
                    System.getenv("PHASE5_DATABASE_PASSWORD"))) {
                if (mode.equals("hold")) {
                    holdDoctor(connection, uuid(args[2]));
                    return;
                }
                connection.setReadOnly(true);
                switch (mode) {
                    case "available-emails" -> {
                        require(count(connection, "SELECT COUNT(*) FROM users WHERE email IN (?,?,?)",
                                args[2], args[3], args[4]) == 0, "A fixture email already exists");
                    }
                    case "schema" -> System.out.println("VERSION " + inspect(connection, owner, Path.of(args[2])));
                    case "slots" -> {
                        slots(connection, uuid(args[2]), uuid(args[3]));
                    }
                    case "slot-history" -> System.out.println(count(connection, """
                            SELECT COUNT(*) FROM appointments a JOIN appointment_slots s ON a.slot_id=s.slot_id
                            WHERE s.doctor_id=? AND s.source_schedule_id=?
                            """, uuid(args[2]), uuid(args[3])));
                    case "slot-count" -> {
                        var start = utcArgument(args[3]);
                        var end = utcArgument(args[4]);
                        try (var query = connection.prepareStatement("""
                                SELECT COUNT(*) FROM appointment_slots
                                WHERE doctor_id=? AND start_at < ? AND end_at > ?
                                """)) {
                            query.setString(1, uuid(args[2]));
                            query.setObject(2, end);
                            query.setObject(3, start);
                            try (var rows = query.executeQuery()) {
                                require(rows.next(), "Missing slot count");
                                System.out.println(rows.getInt(1));
                            }
                        }
                    }
                    case "receipt" -> {
                        receipt(connection, uuid(args[2]));
                    }
                    case "schedules" -> {
                        schedules(connection, uuid(args[2]), scheduleDate);
                    }
                    case "schedule-clocks" -> {
                        try (var query = statement(connection, """
                                SELECT CAST(start_time AS CHAR), CAST(end_time AS CHAR)
                                FROM doctor_schedules WHERE doctor_id=? AND schedule_id=?
                                """, uuid(args[2]), uuid(args[3])); var rows = query.executeQuery()) {
                            require(rows.next(), "Missing schedule clock fields");
                            System.out.printf("%s %s%n", rows.getString(1), rows.getString(2));
                        }
                    }
                    case "links" -> {
                        require(count(connection, "SELECT COUNT(*) FROM doctors WHERE doctor_id=? AND user_id=? AND active=1",
                                uuid(args[2]), uuid(args[3])) == 1, "Doctor profile/account link is missing");
                    }
                    default -> throw new IllegalArgumentException("Unknown check");
                }
            }
        } catch (InvalidArguments error) {
            System.err.println("Invalid JDBC helper arguments.");
            System.exit(2);
        } catch (SQLException error) {
            System.err.println("MySQL login, connection or query failed.");
            System.exit(3);
        } catch (IllegalStateException error) {
            System.err.println("Unexpected JDBC query results.");
            System.exit(4);
        } catch (Exception error) {
            System.err.println("Phase 5 JDBC helper could not complete its check.");
            System.exit(1);
        }
    }

    private static class InvalidArguments extends RuntimeException { }

    static LocalDate validateArguments(String[] args) {
        if (args.length == 0) {
            throw new InvalidArguments();
        }
        try {
            switch (args[0]) {
                case "check" -> requireArguments(args, 1, null);
                case "window" -> {
                    requireArguments(args, 5, null);
                    var date = isoDate(args[1]);
                    var start = date.atTime(LocalTime.parse(args[2]));
                    var end = date.atTime(LocalTime.parse(args[3]));
                    var rules = ZoneId.of(args[4]).getRules();
                    var offsets = rules.getValidOffsets(start);
                    if (!ZoneId.getAvailableZoneIds().contains(args[4]) || !start.isBefore(end)
                            || offsets.size() != 1 || !rules.getValidOffsets(end).equals(offsets)) {
                        throw new InvalidArguments();
                    }
                }
                case "schema" -> {
                    requireArguments(args, 3, null);
                    if (!OWNERS.contains(args[1]) || !Files.isDirectory(Path.of(args[2]))) {
                        throw new InvalidArguments();
                    }
                }
                case "available-emails" -> {
                    requireArguments(args, 5, "patient");
                    for (int i = 2; i < args.length; i++) {
                        if (!args[i].matches("[^\\s@]+@[^\\s@]+") || args[i].length() > 254) {
                            throw new InvalidArguments();
                        }
                    }
                }
                case "hold", "receipt" -> {
                    requireArguments(args, 3, args[0].equals("hold") ? "doctor" : "appointment");
                    uuid(args[2]);
                }
                case "links", "schedule-clocks", "slots", "slot-history" -> {
                    requireArguments(args, 4, Set.of("slots", "slot-history").contains(args[0]) ? "appointment" : "doctor");
                    uuid(args[2]);
                    uuid(args[3]);
                }
                case "schedules" -> {
                    requireArguments(args, 4, "doctor");
                    uuid(args[2]);
                    return isoDate(args[3]);
                }
                case "slot-count" -> {
                    requireArguments(args, 5, "appointment");
                    uuid(args[2]);
                    if (!utcArgument(args[3]).isBefore(utcArgument(args[4]))) {
                        throw new InvalidArguments();
                    }
                }
                default -> throw new InvalidArguments();
            }
            return null;
        } catch (IllegalArgumentException | IllegalStateException | java.time.DateTimeException error) {
            throw new InvalidArguments();
        }
    }

    private static void requireArguments(String[] args, int size, String owner) {
        if (args.length != size || (owner != null && !owner.equals(args[1]))) {
            throw new InvalidArguments();
        }
    }

    private static LocalDate isoDate(String value) {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new InvalidArguments();
        }
        return LocalDate.parse(value);
    }

    private static LocalDateTime utcArgument(String value) {
        return LocalDateTime.ofInstant(Instant.parse(value), ZoneOffset.UTC);
    }

    private static void printWindow(String[] args) {
        var date = isoDate(args[1]);
        var start = date.atTime(LocalTime.parse(args[2]));
        var end = date.atTime(LocalTime.parse(args[3]));
        var offset = ZoneId.of(args[4]).getRules().getValidOffsets(start).getFirst();
        System.out.printf("%s %s%n", start.toInstant(offset), end.toInstant(offset));
    }

    static String url(String owner) {
        return "jdbc:mysql://127.0.0.1:3306/" + owner +
                "_db?sslMode=REQUIRED&connectTimeout=5000&socketTimeout=10000" + TZ;
    }

    static int inspect(Connection connection, String owner, Path migrations) throws Exception {
        int version = 0;
        try (var query = connection.prepareStatement("""
                SELECT version, script, checksum, success FROM flyway_schema_history ORDER BY installed_rank
                """); var rows = query.executeQuery()) {
            while (rows.next()) {
                version++;
                require(rows.getBoolean("success") && Integer.toString(version).equals(rows.getString("version"))
                        && version <= (owner.equals("patient") ? 1 : 2), "Unexpected or failed Flyway history");
                try (var files = Files.list(migrations)) {
                    String prefix = "V" + version + "__";
                    List<Path> matching = files.filter(path -> path.getFileName().toString().startsWith(prefix)
                            && path.toString().endsWith(".sql")).toList();
                    require(matching.size() == 1, "Expected one source migration for the installed version");
                    Path file = matching.getFirst();
                    require(file.getFileName().toString().equals(rows.getString("script"))
                            && checksum(file) == rows.getInt("checksum") && !rows.wasNull(),
                            "Flyway script name or checksum differs from the source migration");
                }
            }
        }
        require(version >= 1, "Flyway V1 history is missing");
        switch (owner) {
            case "patient" -> {
                table(connection, "users", "user_id");
                table(connection, "patients", "patient_id");
                index(connection, "users", "uq_users_email", "email", 0);
                foreignKey(connection, "patients", "fk_patients_user", "user_id", "users", "user_id");
                foreignKeyCount(connection, 1);
            }
            case "doctor" -> {
                table(connection, "doctors", "doctor_id");
                table(connection, "doctor_schedules", "schedule_id");
                index(connection, "doctors", "uq_doctors_user", "user_id", 0);
                foreignKey(connection, "doctor_schedules", "fk_doctor_schedules_doctor", "doctor_id", "doctors", "doctor_id");
                checks(connection, "chk_doctors_fee", "chk_doctor_schedules_time_range", "chk_doctor_schedules_duration");
                foreignKeyCount(connection, version == 2 ? 2 : 1);
                if (version == 2) {
                    table(connection, "pending_schedule_changes", "doctor_id");
                    column(connection, "doctors", "schedule_revision", "bigint", false, "0");
                    column(connection, "doctor_schedules", "active", "tinyint(1)", false, "1");
                    column(connection, "doctor_schedules", "time_zone", "varchar(64)", false, "UTC");
                    column(connection, "doctor_schedules", "starts_at", "datetime(6)", false, null);
                    column(connection, "doctor_schedules", "ends_at", "datetime(6)", false, null);
                    column(connection, "pending_schedule_changes", "doctor_id", "char(36)", false, null);
                    column(connection, "pending_schedule_changes", "command_id", "char(36)", true, null);
                    column(connection, "pending_schedule_changes", "schedule_id", "char(36)", false, null);
                    column(connection, "pending_schedule_changes", "schedule_date", "date", false, null);
                    column(connection, "pending_schedule_changes", "start_time", "time", false, null);
                    column(connection, "pending_schedule_changes", "end_time", "time", false, null);
                    column(connection, "pending_schedule_changes", "slot_duration_minutes", "smallint unsigned", false, null);
                    column(connection, "pending_schedule_changes", "active", "tinyint(1)", false, null);
                    column(connection, "pending_schedule_changes", "time_zone", "varchar(64)", false, null);
                    column(connection, "pending_schedule_changes", "starts_at", "datetime(6)", false, null);
                    column(connection, "pending_schedule_changes", "ends_at", "datetime(6)", false, null);
                    index(connection, "doctor_schedules", "ix_doctor_schedules_overlap", "doctor_id,active,starts_at", 1);
                    foreignKey(connection, "pending_schedule_changes", "fk_pending_schedule_doctor",
                            "doctor_id", "doctors", "doctor_id");
                } else {
                    require(count(connection, """
                            SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                            AND ((table_name='doctors' AND column_name='schedule_revision')
                            OR (table_name='doctor_schedules' AND column_name IN ('active','time_zone','starts_at','ends_at'))
                            OR table_name='pending_schedule_changes')
                            """) == 0, "Doctor V2 objects exist without V2 history");
                }
            }
            case "appointment" -> {
                table(connection, "appointment_slots", "slot_id");
                table(connection, "appointments", "appointment_id");
                index(connection, "appointment_slots", "uq_appointment_slots_doctor_start", "doctor_id,start_at", 0);
                index(connection, "appointments", "uq_appointments_reserved_slot", "reserved_slot_id", 0);
                foreignKey(connection, "appointments", "fk_appointments_slot", "slot_id", "appointment_slots", "slot_id");
                checks(connection, "chk_appointment_slots_time_range", "chk_appointments_fee", "chk_appointments_cancellation");
                foreignKeyCount(connection, 1);
                if (version == 2) {
                    table(connection, "doctor_slot_publications", "doctor_id");
                    column(connection, "appointment_slots", "schedule_retired", "tinyint(1)", false, "0");
                    column(connection, "doctor_slot_publications", "doctor_id", "char(36)", false, null);
                    column(connection, "doctor_slot_publications", "revision", "bigint", false, "0");
                    column(connection, "doctor_slot_publications", "command_id", "char(36)", true, null);
                    column(connection, "doctor_slot_publications", "accepted", "tinyint(1)", false, "0");
                } else {
                    require(count(connection, """
                            SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                            AND ((table_name='appointment_slots' AND column_name='schedule_retired')
                            OR table_name='doctor_slot_publications')
                            """) == 0, "Appointment V2 objects exist without V2 history");
                }
            }
            default -> throw new IllegalArgumentException();
        }
        return version;
    }

    private static int checksum(Path file) throws Exception {
        CRC32 crc = new CRC32();
        boolean first = true;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (first && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            crc.update(line.getBytes(StandardCharsets.UTF_8));
            first = false;
        }
        return (int) crc.getValue();
    }

    private static void table(Connection connection, String name, String key) throws SQLException {
        require(count(connection, """
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name=? AND engine='InnoDB'
                """, name) == 1, "Missing InnoDB table " + name);
        index(connection, name, "PRIMARY", key, 0);
    }

    private static void column(Connection connection, String table, String name, String type, boolean nullable,
                               String defaultValue) throws SQLException {
        require(count(connection, """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND column_name=?
                  AND column_type=? AND is_nullable=? AND column_default <=> ?
                """, table, name, type, nullable ? "YES" : "NO", defaultValue) == 1,
                "Missing or unexpected column definition " + table + "." + name);
    }

    private static void index(Connection connection, String table, String name, String columns, int nonUnique)
            throws SQLException {
        try (var query = statement(connection, """
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=? AND index_name=? AND non_unique=?
                """, table, name, Integer.toString(nonUnique)); var rows = query.executeQuery()) {
            require(rows.next() && columns.equals(rows.getString(1)), "Missing or unexpected index " + name);
        }
    }

    private static void foreignKey(Connection connection, String table, String name, String column, String target, String key)
            throws SQLException {
        require(count(connection, """
                SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE()
                AND table_name=? AND constraint_name=? AND column_name=? AND referenced_table_schema=DATABASE()
                AND referenced_table_name=? AND referenced_column_name=?
                """, table, name, column, target, key) == 1, "Missing or unexpected foreign key " + name);
    }

    private static void foreignKeyCount(Connection connection, int count) throws SQLException {
        require(count(connection, """
                SELECT COUNT(*) FROM information_schema.key_column_usage
                WHERE table_schema=DATABASE() AND referenced_table_schema IS NOT NULL
                """) == count, "Unexpected foreign key count");
    }

    private static void checks(Connection connection, String... names) throws SQLException {
        for (String name : names) {
            require(count(connection, """
                    SELECT COUNT(*) FROM information_schema.table_constraints
                    WHERE constraint_schema=DATABASE() AND constraint_name=? AND constraint_type='CHECK'
                    AND enforced='YES'
                    """, name) == 1, "Missing enforced check " + name);
        }
    }

    private static void holdDoctor(Connection connection, String doctorId) throws Exception {
        connection.setAutoCommit(false);
        try {
            require(count(connection, "SELECT 1 FROM doctors WHERE doctor_id=? FOR UPDATE", doctorId) == 1,
                    "Could not lock the fictional doctor");
            System.out.println("LOCKED");
            System.out.flush();
            Thread.sleep(2500);
        } finally {
            connection.rollback();
        }
    }

    private static void slots(Connection connection, String doctorId, String scheduleId) throws SQLException {
        try (var query = statement(connection, """
                SELECT slot_id, start_at, end_at, slot_status, schedule_retired
                FROM appointment_slots WHERE doctor_id=? AND source_schedule_id=? ORDER BY start_at
                """, doctorId, scheduleId); var rows = query.executeQuery()) {
            while (rows.next()) {
                String status = rows.getString("slot_status");
                require(status != null && Set.of("AVAILABLE", "BLOCKED", "BOOKED").contains(status), "Unexpected slot status");
                System.out.printf("SLOT %s %s %s %s %s%n", uuid(rows.getString("slot_id")), utc(rows, "start_at"),
                        utc(rows, "end_at"), status, rows.getBoolean("schedule_retired") ? "1" : "0");
            }
        }
    }

    private static void receipt(Connection connection, String doctorId) throws SQLException {
        try (var query = statement(connection, """
                SELECT revision, command_id, accepted FROM doctor_slot_publications WHERE doctor_id=?
                """, doctorId); var rows = query.executeQuery()) {
            require(rows.next(), "Publication receipt missing");
            System.out.printf("RECEIPT %d %s %s%n", rows.getLong("revision"), uuid(rows.getString("command_id")),
                    rows.getBoolean("accepted") ? "1" : "0");
        }
    }

    private static void schedules(Connection connection, String doctorId, LocalDate day) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT schedule_id, starts_at, ends_at, active FROM doctor_schedules
                WHERE doctor_id=? AND schedule_date=? ORDER BY starts_at
                """)) {
            query.setString(1, doctorId);
            query.setObject(2, day, JDBCType.DATE);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    System.out.printf("SCHEDULE %s %s %s %s%n", uuid(rows.getString("schedule_id")), utc(rows, "starts_at"),
                            utc(rows, "ends_at"), rows.getBoolean("active") ? "1" : "0");
                }
            }
        }
        try (var query = statement(connection, """
                SELECT d.schedule_revision, p.command_id, p.schedule_id, p.schedule_date,
                       CAST(p.start_time AS CHAR) AS local_start, CAST(p.end_time AS CHAR) AS local_end,
                       p.time_zone, p.starts_at, p.ends_at, p.slot_duration_minutes, p.active
                FROM doctors d LEFT JOIN pending_schedule_changes p ON d.doctor_id=p.doctor_id WHERE d.doctor_id=?
                """, doctorId); var rows = query.executeQuery()) {
            require(rows.next(), "Doctor revision missing");
            String command = rows.getString("command_id");
            System.out.printf("REVISION %d%n", rows.getLong("schedule_revision"));
            if (command != null) {
                String zone = rows.getString("time_zone");
                require(zone != null && zone.matches("[A-Za-z0-9_+./-]+"), "Unexpected pending timezone");
                System.out.printf("PENDING %s %s %s %s %s %s %s %s %d %s%n",
                        uuid(command), uuid(rows.getString("schedule_id")), rows.getObject("schedule_date", LocalDate.class),
                        rows.getString("local_start"), rows.getString("local_end"), zone, utc(rows, "starts_at"),
                        utc(rows, "ends_at"), rows.getInt("slot_duration_minutes"), rows.getBoolean("active") ? "1" : "0");
            }
        }
    }

    private static String utc(ResultSet rows, String column) throws SQLException {
        var value = rows.getObject(column, LocalDateTime.class);
        require(value != null, "Missing UTC timestamp");
        return value.toInstant(ZoneOffset.UTC).toString();
    }

    private static int count(Connection connection, String sql, String... values) throws SQLException {
        try (var query = statement(connection, sql, values); var rows = query.executeQuery()) {
            return rows.next() ? rows.getInt(1) : 0;
        }
    }

    private static PreparedStatement statement(Connection connection, String sql, String... values) throws SQLException {
        var statement = connection.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) {
            statement.setString(i + 1, values[i]);
        }
        return statement;
    }

    private static String uuid(String value) {
        require(value != null && value.matches("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"),
                "Invalid UUID");
        return UUID.fromString(value).toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message); }
    }
}
