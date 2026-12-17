import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Targets only the rows recorded by the interrupted Phase 5.1 run. */
class RepairPhase5Schedule {
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final String SCHEDULE = "fec26c9d-6e73-4763-a8f6-630c77793089";
    private static final List<String> SLOTS = List.of(
            "c08bd07e-94dc-4f9f-85b7-ce3439d54bd4", "b178624a-eff4-470c-a0ad-f22f138f301b",
            "d85c042c-3d6c-4bb0-9f02-5edda4e1c5ee", "17aea364-3193-4e96-a157-d9b961dc9a36");
    private static final LocalDateTime OLD_START = LocalDateTime.parse("2026-12-24T22:00:00");
    private static final LocalDateTime NEW_START = LocalDateTime.parse("2026-12-25T03:30:00");
    private static final String EXPECTED_SCHEDULE = """
            doctor_id=? AND schedule_id=? AND schedule_date='2026-12-25'
            AND time_zone='Asia/Kolkata' AND slot_duration_minutes=30 AND active=1
            """;
    private static final String TARGET_SLOT = """
            doctor_id=? AND source_schedule_id=? AND slot_id=? AND start_at=? AND end_at=?
            AND slot_status='AVAILABLE' AND schedule_retired=0
            """;

    public static void main(String[] args) {
        try {
            String mode = args[0];
            if (mode.equals("check")) {
                require(SLOTS.stream().map(UUID::fromString).distinct().count() == 4,
                        "The repair must name four distinct slots.");
                require(OLD_START.plusMinutes(330).equals(NEW_START), "The repair window is inconsistent.");
                System.out.println("PASS: fixed recovery scope and time intervals.");
                return;
            }
            boolean apply = mode.equals("apply");
            require(apply || mode.equals("inspect"), "Unknown recovery mode.");
            try (var connection = DriverManager.getConnection(
                    "jdbc:mysql://127.0.0.1:3306/?sslMode=REQUIRED&connectTimeout=5000&socketTimeout=30000",
                    System.getenv("PHASE5_REPAIR_USER"), System.getenv("PHASE5_REPAIR_PASSWORD"))) {
                run(connection, apply);
            }
        } catch (SQLException error) {
            System.err.printf("Database check or correction failed (MySQL error %d). If commit was attempted, inspect the rows before retrying.%n",
                    error.getErrorCode());
            System.exit(1);
        } catch (RepairCheckException error) {
            System.err.println(error.getMessage());
            System.exit(1);
        } catch (Exception error) {
            System.err.println("The repair could not complete. No raw database output is available.");
            System.exit(1);
        }
    }

    private static void run(Connection db, boolean apply) throws SQLException {
        db.setReadOnly(!apply);
        db.setTransactionIsolation(apply ? Connection.TRANSACTION_SERIALIZABLE : Connection.TRANSACTION_REPEATABLE_READ);
        db.setAutoCommit(false);
        try {
            String lock = apply ? " FOR UPDATE" : "";
            require("1".equals(one(db, "SELECT schedule_revision FROM doctor_db.doctors WHERE doctor_id=? AND active=1" + lock, DOCTOR)),
                    "Doctor profile or initial publication revision differs.");
            String receipt = one(db, """
                    SELECT command_id FROM appointment_db.doctor_slot_publications
                    WHERE doctor_id=? AND revision=1 AND accepted=1
                    """ + lock, DOCTOR);
            require(receipt != null && UUID.fromString(receipt).toString().equals(receipt),
                    "Expected one accepted initial publication receipt.");

            verifySchedule(db, false, lock);
            for (int i = 0; i < SLOTS.size(); i++) {
                require(one(db, "SELECT slot_id FROM appointment_db.appointment_slots WHERE " + TARGET_SLOT + lock,
                        slotParameters(i, OLD_START)) != null, "A reported slot no longer matches its stored pre-repair state.");
            }
            require(count(db, """
                    SELECT COUNT(*) FROM appointment_db.appointment_slots
                    WHERE doctor_id=? AND source_schedule_id=?
                    """, DOCTOR, SCHEDULE) == 4, "Unexpected slot count for the target schedule.");
            validateConflicts(db);
            if (!apply) {
                db.rollback();
                System.out.println("PASS: read-only preconditions, receipt, pending state, reservation history and conflicts.");
                return;
            }

            updateSchedule(db, "doctor_schedules", "");
            updateSchedule(db, "pending_schedule_changes", " AND command_id IS NULL");
            for (int i = 0; i < SLOTS.size(); i++) {
                var old = slotParameters(i, OLD_START);
                require(update(db, "UPDATE appointment_db.appointment_slots SET start_at=?, end_at=? WHERE " + TARGET_SLOT,
                        NEW_START.plusMinutes(i * 30L), NEW_START.plusMinutes((i + 1) * 30L),
                        old[0], old[1], old[2], old[3], old[4]) == 1, "Slot update affected an unexpected row count.");
            }

            verifySchedule(db, true, "");
            for (int i = 0; i < SLOTS.size(); i++) {
                require(one(db, "SELECT slot_id FROM appointment_db.appointment_slots WHERE " + TARGET_SLOT,
                        slotParameters(i, NEW_START)) != null, "Corrected slot readback failed.");
            }
            require(receipt.equals(one(db, """
                    SELECT command_id FROM appointment_db.doctor_slot_publications
                    WHERE doctor_id=? AND revision=1 AND accepted=1
                    """, DOCTOR)), "The original publication receipt changed.");
            validateConflicts(db);
            db.commit();
            System.out.println("PASS: committed exactly one schedule, one consumed pending row and four existing slots.");
        } catch (SQLException | RuntimeException error) {
            db.rollback();
            throw error;
        }
    }

    private static void verifySchedule(Connection db, boolean corrected, String lock) throws SQLException {
        String clocks = corrected
                ? " AND start_time='09:00:00' AND end_time='11:00:00' AND starts_at=? AND ends_at=? "
                : " AND start_time='03:30:00' AND end_time='05:30:00' AND starts_at=? AND ends_at=? ";
        var start = corrected ? NEW_START : OLD_START;
        require(SCHEDULE.equals(one(db, "SELECT schedule_id FROM doctor_db.doctor_schedules WHERE "
                + EXPECTED_SCHEDULE + clocks + lock, DOCTOR, SCHEDULE, start, start.plusHours(2))),
                "The exact schedule fields do not match.");
        require(SCHEDULE.equals(one(db, "SELECT schedule_id FROM doctor_db.pending_schedule_changes WHERE "
                + EXPECTED_SCHEDULE + clocks + " AND command_id IS NULL " + lock,
                DOCTOR, SCHEDULE, start, start.plusHours(2))),
                "The consumed pending row is missing, differs, or has an active command.");
    }

    private static void updateSchedule(Connection db, String table, String pendingGuard) throws SQLException {
        require(update(db, "UPDATE doctor_db." + table + """
                 SET start_time='09:00:00',end_time='11:00:00',starts_at=?,ends_at=? WHERE
                """ + EXPECTED_SCHEDULE + """
                 AND start_time='03:30:00' AND end_time='05:30:00' AND starts_at=? AND ends_at=?
                """ + pendingGuard, NEW_START, NEW_START.plusHours(2), DOCTOR, SCHEDULE, OLD_START,
                OLD_START.plusHours(2)) == 1, "Schedule update affected an unexpected row count.");
    }

    private static void validateConflicts(Connection db) throws SQLException {
        require(count(db, """
                SELECT COUNT(*) FROM appointment_db.appointments
                WHERE slot_id IN (?,?,?,?)
                """, SLOTS.toArray()) == 0, "Appointment history exists for a target slot.");
        require(count(db, """
                SELECT COUNT(*) FROM doctor_db.doctor_schedules
                WHERE doctor_id=? AND schedule_id<>? AND active=1 AND starts_at < ? AND ends_at > ?
                """, DOCTOR, SCHEDULE, NEW_START.plusHours(2), NEW_START) == 0,
                "Another active schedule overlaps the corrected window.");
        require(count(db, """
                SELECT COUNT(*) FROM appointment_db.appointment_slots
                WHERE doctor_id=? AND slot_id NOT IN (?,?,?,?)
                  AND ((schedule_retired=0 AND start_at < ? AND end_at > ?) OR start_at IN (?,?,?,?))
                """, DOCTOR, SLOTS.get(0), SLOTS.get(1), SLOTS.get(2), SLOTS.get(3),
                NEW_START.plusHours(2), NEW_START, NEW_START, NEW_START.plusMinutes(30),
                NEW_START.plusHours(1), NEW_START.plusMinutes(90)) == 0, "Another slot conflicts at the destination.");
    }

    private static Object[] slotParameters(int index, LocalDateTime first) {
        return new Object[] {DOCTOR, SCHEDULE, SLOTS.get(index),
                first.plusMinutes(index * 30L), first.plusMinutes((index + 1) * 30L)};
    }

    private static int count(Connection db, String sql, Object... values) throws SQLException {
        return Integer.parseInt(one(db, sql, values));
    }

    private static String one(Connection db, String sql, Object... values) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, values);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) { return null; }
                String value = rows.getString(1);
                require(!rows.next(), "A targeted query returned multiple rows.");
                return value;
            }
        }
    }

    private static int update(Connection db, String sql, Object... values) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i + 1, values[i]);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new RepairCheckException(message); }
    }

    private static class RepairCheckException extends RuntimeException {
        RepairCheckException(String message) { super(message); }
    }
}
