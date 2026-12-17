import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Set;
import org.flywaydb.core.Flyway;

/** Runs only one approved V2 migration. It never starts a microservice. */
class MigratePhase5 {
    public static void main(String[] args) {
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Class.forName("org.flywaydb.database.mysql.MySQLDatabaseType");
            var configuration = Flyway.configure();
            if (args[0].equals("check")) {
                return;
            }
            String owner = args[0];
            if (!Set.of("doctor", "appointment").contains(owner)) {
                throw new IllegalArgumentException();
            }
            var migrations = Path.of(args[1]);
            String username = System.getenv("PHASE5_MIGRATION_USER");
            String password = System.getenv("PHASE5_MIGRATION_PASSWORD");
            String url = VerifyPhase5.url(owner).replace("socketTimeout=10000", "socketTimeout=0");
            try (var connection = DriverManager.getConnection(url, username, password)) {
                connection.setReadOnly(true);
                if (VerifyPhase5.inspect(connection, owner, migrations) != 1) {
                    throw new IllegalStateException("Expected a clean V1 before the approved V2 migration");
                }
            }
            var flyway = configuration.dataSource(url, username, password)
                    .locations("filesystem:" + migrations.toAbsolutePath())
                    .target("2")
                    .cleanDisabled(true)
                    .baselineOnMigrate(false)
                    .validateOnMigrate(true)
                    .load();
            if (flyway.migrate().migrationsExecuted != 1) {
                throw new IllegalStateException("Expected exactly one migration");
            }
            try (var connection = DriverManager.getConnection(url, username, password)) {
                connection.setReadOnly(true);
                if (VerifyPhase5.inspect(connection, owner, migrations) != 2) {
                    throw new IllegalStateException("Expected successful V2 history and schema");
                }
            }
        } catch (Exception error) {
            System.err.println("Migration did not pass. Inspect history and schema before retrying.");
            System.exit(1);
        }
    }
}
