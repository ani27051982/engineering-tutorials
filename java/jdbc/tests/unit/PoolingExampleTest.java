package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.pooling.PoolingExample;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link PoolingExample} on H2: configuration, reuse and exhaustion.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PoolingExampleTest {

    /** The configuration is a fixed-size pool with the MySQL statement cache where it applies. */
    @Test
    void config() {
        HikariConfig mysql = PoolingExample.config(Databases.MYSQL, 4, 1000, 0);
        assertEquals(4, mysql.getMaximumPoolSize());
        assertEquals(4, mysql.getMinimumIdle());
        assertEquals("true", mysql.getDataSourceProperties().getProperty("cachePrepStmts"));
        assertTrue(PoolingExample.config(Databases.H2, 2, 1000, 0).getDataSourceProperties().isEmpty());
    }

    /** Many borrowers share at most poolSize physical connections. */
    @Test
    @SuppressWarnings("try") // the connection only keeps the in-memory database alive
    void connectionsAreReused() throws Exception {
        try (Connection ignored = H2Fixture.freshBooks();
             HikariDataSource pool = new HikariDataSource(PoolingExample.config(Databases.H2, 2, 1000, 0))) {
            Set<String> sessions = PoolingExample.sessionsUsed(pool, Databases.H2, 20, 6, 5);
            assertTrue(sessions.size() <= 2, sessions.toString());
        }
    }

    /** Error path: an exhausted pool times out with SQLTransientConnectionException. */
    @Test
    void exhaustedPoolTimesOut() throws SQLException {
        try (HikariDataSource pool = new HikariDataSource(PoolingExample.config(Databases.H2, 2, 250, 0))) {
            assertInstanceOf(SQLTransientConnectionException.class, PoolingExample.exhaust(pool, 2));
            assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections());
        }
    }

    /** HikariCP's close() returns the connection and closes the statements the borrower forgot. */
    @Test
    @SuppressWarnings("resource") // the statement is left open on purpose
    void returningAConnectionClosesForgottenStatements() throws SQLException {
        try (HikariDataSource pool = new HikariDataSource(PoolingExample.config(Databases.H2, 1, 1000, 0))) {
            Statement forgotten;
            try (Connection conn = pool.getConnection()) {
                forgotten = conn.createStatement().unwrap(org.h2.jdbc.JdbcStatement.class);
                assertFalse(forgotten.isClosed());
            }
            assertTrue(forgotten.isClosed());
        }
    }
}
