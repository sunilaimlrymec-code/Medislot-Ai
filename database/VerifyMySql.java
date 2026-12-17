import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

// Standalone JDBC verifier. It does not belong to any application module.
class VerifyMySql {
    private static final Set<String> OWNERS = Set.of("patient", "doctor", "appointment", "billing");
    private static final Set<String> GRANTS = Set.of("SELECT", "INSERT", "UPDATE", "CREATE", "INDEX", "REFERENCES");

    private static final String[][] PATIENT = {
        {"users", "user_id", "uq_users_email:email", "ix_users_role_active:role,active"},
        {"patients", "patient_id", "uq_patients_user:user_id"}
    };
    private static final String[][] DOCTOR = {
        {"doctors", "doctor_id", "uq_doctors_user:user_id", "ix_doctors_specialization_active:specialization,active", "ix_doctors_fee:consultation_fee"},
        {"doctor_schedules", "schedule_id", "ix_doctor_schedules_doctor_date_start:doctor_id,schedule_date,start_time"}
    };
    private static final String[][] APPOINTMENT = {
        {"appointment_slots", "slot_id", "uq_appointment_slots_doctor_start:doctor_id,start_at",
            "ix_appointment_slots_doctor_status_start:doctor_id,slot_status,start_at", "ix_appointment_slots_schedule:source_schedule_id"},
        {"appointments", "appointment_id", "uq_appointments_reserved_slot:reserved_slot_id", "ix_appointments_slot:slot_id",
            "ix_appointments_patient_booked:patient_id,booked_at", "ix_appointments_doctor_booked:doctor_id,booked_at",
            "ix_appointments_status_booked:appointment_status,booked_at"}
    };
    private static final String[][] BILLING = {
        {"bills", "bill_id", "uq_bills_invoice_number:invoice_number", "uq_bills_appointment:appointment_id",
            "ix_bills_patient_created:patient_id,created_at", "ix_bills_doctor_created:doctor_id,created_at",
            "ix_bills_status_created:payment_status,created_at"}
    };

    public static void main(String[] args) {
        if (args.length != 2 || !OWNERS.contains(args[1])
                || !Set.of("preflight", "schema", "booking").contains(args[0])
                || (args[0].equals("booking") && !args[1].equals("appointment"))) {
            System.out.println("Invalid JDBC helper arguments.");
            System.exit(2);
            return;
        }
        String mode = args[0];
        String owner = args[1];
        String schema = owner + "_db";
        String user = "medislot_" + owner;
        String url = "jdbc:mysql://127.0.0.1:3306/" + schema
                + "?sslMode=REQUIRED&connectTimeout=5000&socketTimeout=10000"
                + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true";
        try (var connection = DriverManager.getConnection(url, user, System.getenv("MEDISLOT_VERIFY_PASSWORD"))) {
            switch (mode) {
                case "preflight" -> preflight(connection, schema, user);
                case "schema" -> inspect(connection, owner, schema);
                case "booking" -> verifyBooking(connection);
                default -> throw new IllegalStateException("Unknown verification mode");
            }
        } catch (SQLException error) {
            System.out.printf("%s %s failed (SQLState %s, MySQL code %d).%n",
                    schema, mode, error.getSQLState(), error.getErrorCode());
            System.exit(3);
        } catch (IllegalStateException error) {
            System.out.printf("%s %s failed: %s%n", schema, mode, error.getMessage());
            System.exit(4);
        }
    }

    private static void preflight(Connection connection, String schema, String user) throws SQLException {
        require(scalar(connection, "SELECT DATABASE()").equals(schema), "Unexpected default database");
        require(scalar(connection, "SELECT CURRENT_USER()").equals(user + "@localhost"), "Unexpected authenticated account");
        require(scalar(connection, "SELECT @@GLOBAL.partial_revokes").equals("0"), "Expected partial_revokes=0");
        require(scalar(connection, "SELECT @@SESSION.sql_mode").contains("STRICT_"), "Strict SQL mode is inactive");

        int schemaGrants = 0;
        try (var statement = connection.createStatement(); var results = statement.executeQuery("SHOW GRANTS")) {
            while (results.next()) {
                String grant = results.getString(1);
                if (grant.startsWith("GRANT USAGE ON *.* TO ") && !grant.contains(" WITH ")) {
                    continue;
                }
                String scope = " ON `" + schema.replace("_", "\\_") + "`.* TO ";
                int separator = grant.indexOf(scope);
                require(grant.startsWith("GRANT ") && separator > 6 && !grant.contains(" WITH "),
                        "Unexpected privilege scope or grant option");
                Set<String> actual = new HashSet<>(Arrays.asList(grant.substring(6, separator).split(", ")));
                require(actual.equals(GRANTS), "Schema privileges differ from documented grants");
                schemaGrants++;
            }
        }
        require(schemaGrants == 1, "Expected one schema privilege grant");
        for (String other : OWNERS) {
            String otherSchema = other + "_db";
            if (!otherSchema.equals(schema)) {
                try (var statement = connection.createStatement()) {
                    statement.execute("USE " + otherSchema);
                    throw new IllegalStateException("Cross-schema access was unexpectedly allowed");
                } catch (SQLException error) {
                    if (error.getErrorCode() != 1044) {
                        throw error;
                    }
                }
            }
        }
        System.out.println(schema + ": TLS JDBC login, exact grants and cross-schema denial PASS");
    }

    private static void inspect(Connection connection, String owner, String schema) throws SQLException {
        require(scalar(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1' AND success=1")
                .equals("1"), "Expected one successful Flyway V1");
        require(scalar(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0").equals("0"),
                "Flyway history contains a failed migration");

        String[][] tables = switch (owner) {
            case "patient" -> PATIENT;
            case "doctor" -> DOCTOR;
            case "appointment" -> APPOINTMENT;
            case "billing" -> BILLING;
            default -> throw new IllegalStateException("Unknown database");
        };
        for (String[] table : tables) {
            require(scalar(connection, """
                    SELECT COUNT(*) FROM information_schema.tables
                    WHERE table_schema=DATABASE() AND table_name=? AND engine='InnoDB'
                      AND table_collation LIKE 'utf8mb4%'
                    """, table[0]).equals("1"), "Missing InnoDB utf8mb4 table " + table[0]);
            checkIndex(connection, table[0], "PRIMARY", table[1], 0);
            for (int i = 2; i < table.length; i++) {
                String[] index = table[i].split(":");
                checkIndex(connection, table[0], index[0], index[1], index[0].startsWith("uq_") ? 0 : 1);
            }
        }

        switch (owner) {
            case "patient" -> checkForeignKey(connection, "patients", "fk_patients_user", "user_id", "users", "user_id");
            case "doctor" -> checkForeignKey(connection, "doctor_schedules", "fk_doctor_schedules_doctor", "doctor_id", "doctors", "doctor_id");
            case "appointment" -> {
                checkForeignKey(connection, "appointments", "fk_appointments_slot", "slot_id", "appointment_slots", "slot_id");
                require(scalar(connection, """
                        SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                          AND table_name='appointments' AND column_name='reserved_slot_id' AND extra='STORED GENERATED'
                        """).equals("1"), "Reservation key is not a stored generated column");
            }
            default -> { }
        }
        String expectedForeignKeys = owner.equals("billing") ? "0" : "1";
        require(scalar(connection, """
                SELECT COUNT(*) FROM information_schema.key_column_usage
                WHERE table_schema=DATABASE() AND referenced_table_name IS NOT NULL
                """).equals(expectedForeignKeys), "Unexpected foreign keys in " + schema);
        System.out.println(schema + ": Flyway V1, tables, primary keys, local foreign keys, unique constraints and indexes PASS");
    }

    private static void checkIndex(Connection connection, String table, String name, String columns, int nonUnique)
            throws SQLException {
        String actual = scalar(connection, """
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index)
                FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=? AND index_name=? AND non_unique=?
                """, table, name, nonUnique);
        require(columns.equals(actual), "Missing or mismatched index " + table + "." + name);
    }

    private static void checkForeignKey(Connection connection, String table, String name, String column,
                                        String targetTable, String targetColumn) throws SQLException {
        require(scalar(connection, """
                SELECT COUNT(*) FROM information_schema.key_column_usage
                WHERE table_schema=DATABASE() AND table_name=? AND constraint_name=? AND column_name=?
                  AND referenced_table_schema=DATABASE() AND referenced_table_name=? AND referenced_column_name=?
                """, table, name, column, targetTable, targetColumn).equals("1"), "Missing local foreign key " + name);
    }

    private static void verifyBooking(Connection connection) throws SQLException {
        String slot = UUID.randomUUID().toString();
        String doctor = UUID.randomUUID().toString();
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        connection.setAutoCommit(false);
        try {
            update(connection, """
                    INSERT INTO appointment_slots (slot_id, doctor_id, source_schedule_id, start_at, end_at)
                    VALUES (?, ?, ?, UTC_TIMESTAMP(6) + INTERVAL 1 DAY,
                            UTC_TIMESTAMP(6) + INTERVAL 1470 MINUTE)
                    """, slot, doctor, UUID.randomUUID().toString());
            insertAppointment(connection, first, slot, doctor);
            try {
                insertAppointment(connection, second, slot, doctor);
                throw new IllegalStateException("A duplicate booking unexpectedly succeeded");
            } catch (SQLException error) {
                if (error.getErrorCode() != 1062 || !error.getMessage().contains("uq_appointments_reserved_slot")) {
                    throw error;
                }
            }
            require(update(connection, """
                    UPDATE appointments SET appointment_status='CANCELLED', cancelled_at=UTC_TIMESTAMP(6)
                    WHERE appointment_id=?
                    """, first) == 1, "Could not cancel the test appointment");
            insertAppointment(connection, second, slot, doctor);
            require(scalar(connection, """
                    SELECT COUNT(*) FROM appointments WHERE slot_id=? AND
                    ((appointment_id=? AND appointment_status='CANCELLED' AND reserved_slot_id IS NULL)
                     OR (appointment_id=? AND appointment_status='CONFIRMED' AND reserved_slot_id=?))
                    """, slot, first, second, slot).equals("2"), "Rebooking or cancelled history check failed");
        } finally {
            connection.rollback();
        }
        connection.setAutoCommit(true);
        require(scalar(connection, "SELECT COUNT(*) FROM appointments WHERE slot_id=?", slot).equals("0"),
                "Test appointment rows remained after rollback");
        require(scalar(connection, "SELECT COUNT(*) FROM appointment_slots WHERE slot_id=?", slot).equals("0"),
                "Test slot remained after rollback");
        System.out.println("appointment_db: duplicate rejected by reservation key, cancellation and rebooking PASS; rollback confirmed");
    }

    private static void insertAppointment(Connection connection, String id, String slot, String doctor) throws SQLException {
        update(connection, """
                INSERT INTO appointments (appointment_id, patient_id, doctor_id, slot_id, consultation_fee)
                VALUES (?, ?, ?, ?, 500.00)
                """, id, UUID.randomUUID().toString(), doctor, slot);
    }

    private static int update(Connection connection, String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            return statement.executeUpdate();
        }
    }

    private static String scalar(Connection connection, String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (var result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) {
            throw new IllegalStateException(failure);
        }
    }
}
