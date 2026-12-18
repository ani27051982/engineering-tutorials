package support;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import com.tutorials.langchain4j.support.PostgresUrl;

/**
 * Postgres helpers for integration tests. Tests skip only when {@code PGVECTOR_URL} is unset; if it
 * is set but wrong, they fail loudly. Every table is named {@code langchain4j_<purpose>_<random>}
 * and dropped by the test that made it.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Pg {

    private Pg() {
    }

    /** Parsed {@code PGVECTOR_URL}, or a skipped test when it is not set. */
    public static PostgresUrl urlOrSkip() {
        String url = System.getenv(PostgresUrl.ENV);
        assumeTrue(url != null && !url.isBlank(), PostgresUrl.ENV + " is not set, skipping Postgres test");
        return PostgresUrl.parse(url);
    }

    /** A fresh, section-prefixed table name. */
    public static String tableName(String purpose) {
        return "langchain4j_" + purpose + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    public static void dropTable(PostgresUrl url, String table) {
        try (Connection connection = url.dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + table);
        } catch (SQLException e) {
            throw new IllegalStateException("could not drop " + table, e);
        }
    }

    public static boolean tableExists(PostgresUrl url, String table) {
        try (Connection connection = url.dataSource().getConnection();
                var statement = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            statement.setString(1, table);
            try (var rs = statement.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
