import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Tests the live probe's guards without a database or a password. */
class TestPhase5ExistsReadOnly {
    public static void main(String[] args) throws SQLException {
        var success = new FakeConnection(3306, "medislot_appointment@localhost", "appointment_db", "TLS", false);
        ProbePhase5ExistsReadOnly.inspect(success.connection, connection -> {
            require(connection == success.connection, "Queries did not receive the verified connection");
            success.events.add("query callback");
        });
        require(success.events.equals(List.of("read only", "manual commit", "START TRANSACTION READ ONLY",
                "target", "TLS", "query callback", "rollback")), "Transaction sequence was wrong");

        for (var blocked : List.of(new FakeConnection(3306, "medislot_appointment@localhost", "doctor_db", "TLS", false),
                new FakeConnection(3306, "medislot_appointment@localhost", "appointment_db", "", false),
                new FakeConnection(3306, "medislot_appointment@localhost", "appointment_db", "TLS", true),
                new FakeConnection(3307, "medislot_appointment@localhost", "appointment_db", "TLS", false),
                new FakeConnection(3306, "medislot_appointment@127.0.0.1", "appointment_db", "TLS", false))) {
            try {
                ProbePhase5ExistsReadOnly.inspect(blocked.connection, connection -> {
                    throw new AssertionError("Query ran after a failed guard");
                });
                throw new AssertionError("Failed guard was ignored");
            } catch (IllegalStateException | SQLException expected) {
                require(blocked.events.getLast().equals("rollback"), "Guard failure did not roll back");
            }
        }

        var failedQuery = new FakeConnection(3306, "medislot_appointment@localhost", "appointment_db", "TLS", false);
        var failure = new SQLException("offline test exception detail", "HY000", 1);
        try {
            ProbePhase5ExistsReadOnly.inspect(failedQuery.connection, connection -> { throw failure; });
            throw new AssertionError("Query error was ignored");
        } catch (SQLException expected) {
            require(expected == failure, "Unexpected query error");
            require(failedQuery.events.getLast().equals("rollback"), "Query failure did not roll back");
        }

        var output = new ByteArrayOutputStream();
        PrintStream stdout = System.out;
        try (var captured = new PrintStream(output)) {
            System.setOut(captured);
            ProbePhase5Exists.failure("Read-only probe stopped", failure);
        } finally {
            System.setOut(stdout);
        }
        require(output.toString().strip().equals("Read-only probe stopped: SQLException SQLState HY000 MySQL 1"),
                "Unexpected diagnostic output");
        System.out.println("PASS: offline target, TLS, explicit read-only transaction, rollback, connection reuse and diagnostic checks.");
    }

    private static class FakeConnection {
        final List<String> events = new ArrayList<>();
        final Connection connection;

        FakeConnection(int port, String account, String schema, String cipher, boolean failStart) {
            connection = fake(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "setReadOnly" -> { require(Boolean.TRUE.equals(args[0]), "Read-only hint missing"); events.add("read only"); yield null; }
                case "setAutoCommit" -> { require(Boolean.FALSE.equals(args[0]), "Autocommit left on"); events.add("manual commit"); yield null; }
                case "rollback" -> { events.add("rollback"); yield null; }
                case "createStatement" -> fake(Statement.class, (statement, operation, parameters) -> switch (operation.getName()) {
                    case "execute" -> {
                        events.add((String) parameters[0]);
                        if (failStart) { throw new SQLException(); }
                        yield false;
                    }
                    case "executeQuery" -> {
                        String sql = (String) parameters[0];
                        if (sql.equals("SELECT @@port, CURRENT_USER(), DATABASE(), @@version")) {
                            events.add("target");
                            yield row(port, account, schema, "8.0.46");
                        }
                        require(sql.equals("SHOW SESSION STATUS LIKE 'Ssl_cipher'"), "Unexpected query");
                        events.add("TLS");
                        yield row("Ssl_cipher", cipher);
                    }
                    case "close" -> null;
                    default -> throw new AssertionError(operation.getName());
                });
                default -> throw new AssertionError(method.getName());
            });
        }
    }

    private static ResultSet row(Object... columns) {
        return fake(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
            case "next" -> true;
            case "getInt", "getString" -> columns[(Integer) args[0] - 1];
            case "close" -> null;
            default -> throw new AssertionError(method.getName());
        });
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
