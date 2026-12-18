package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate7.support.CountingDataSource;
import java.io.PrintWriter;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the counting pool behind lessons 4 and 11, on its own H2 database: what it counts,
 * how it reuses and cleans up connections, and the {@link DataSource} methods Hibernate may call.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CountingDataSourceTest {

    private CountingDataSource ds;

    @BeforeEach
    void open() throws SQLException {
        ds = new CountingDataSource("jdbc:h2:mem:counting_ds_test;DB_CLOSE_DELAY=-1", "sa", "");
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS t (n INT)");
            s.execute("DELETE FROM t");
        }
        ds.reset();
    }

    @AfterEach
    void close() {
        ds.close();
    }

    /** Single executions, batched rows and batches are counted separately; reset clears them. */
    @Test
    void countsExecutionsRowsAndBatches() throws SQLException {
        try (Connection c = ds.getConnection()) {
            try (Statement s = c.createStatement()) {
                s.executeUpdate("INSERT INTO t VALUES (1)");
                try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM t")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
                s.executeLargeUpdate("INSERT INTO t VALUES (2)");
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?)")) {
                for (int i = 10; i < 13; i++) {
                    ps.setInt(1, i);
                    ps.addBatch();
                }
                assertEquals(3, ps.executeBatch().length);
                ps.setInt(1, 20);
                ps.addBatch();
                ps.executeLargeBatch();
            }
        }
        assertEquals(3, ds.executions());
        assertEquals(4, ds.batchedRows());
        assertEquals(2, ds.batches());
        ds.reset();
        assertEquals(0, ds.executions() + ds.batchedRows() + ds.batches());
    }

    /** A CallableStatement is wrapped as one too, so its execute() counts. */
    @Test
    void callableStatementsAreCounted() throws SQLException {
        try (Connection c = ds.getConnection(); CallableStatement cs = c.prepareCall("CALL 1 + 1")) {
            assertTrue(cs.execute());
        }
        assertEquals(1, ds.executions());
    }

    /** Closing hands the physical connection back (rolled back first); the next caller reuses it. */
    @Test
    void closedConnectionsAreReusedWithoutTheirTransaction() throws SQLException {
        Connection first = ds.getConnection();
        Connection physical = first.unwrap(Connection.class);
        first.setAutoCommit(false);
        try (Statement s = first.createStatement()) {
            s.executeUpdate("INSERT INTO t VALUES (99)");
        }
        assertFalse(first.isClosed());
        first.close();
        first.close(); // a second close is ignored
        assertTrue(first.isClosed());

        try (Connection second = ds.getConnection(); Statement s = second.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM t")) {
            assertSame(physical, second.unwrap(Connection.class), "the same physical connection");
            assertTrue(second.getAutoCommit(), "auto-commit restored");
            rs.next();
            assertEquals(0, rs.getInt(1), "the open transaction was rolled back");
        }
    }

    /** Two connections in use at once are two physical connections; close() shuts both. */
    @Test
    void closeShutsEveryPhysicalConnection() throws SQLException {
        Connection a = ds.getConnection();
        Connection b = ds.getConnection();
        Connection physicalA = a.unwrap(Connection.class);
        Connection physicalB = b.unwrap(Connection.class);
        assertFalse(physicalA == physicalB);
        a.close();
        ds.close();
        assertTrue(physicalA.isClosed());
        assertTrue(physicalB.isClosed());
        ds.close(); // nothing left to close
    }

    /** The parts of DataSource the tutorial does not use answer with fixed values or refuse. */
    @Test
    void unusedDataSourceMethods() throws SQLException {
        assertEquals("jdbc:h2:mem:counting_ds_test;DB_CLOSE_DELAY=-1", ds.url());
        assertThrows(SQLFeatureNotSupportedException.class, () -> ds.getConnection("other", "secret"));
        assertThrows(SQLFeatureNotSupportedException.class, ds::getParentLogger);
        ds.setLogWriter(new PrintWriter(System.err));
        assertNull(ds.getLogWriter());
        ds.setLoginTimeout(5);
        assertEquals(0, ds.getLoginTimeout());
        assertTrue(ds.isWrapperFor(DataSource.class));
        assertFalse(ds.isWrapperFor(Connection.class));
        assertSame(ds, ds.unwrap(CountingDataSource.class));
        SQLException e = assertThrows(SQLException.class, () -> ds.unwrap(Connection.class));
        assertTrue(e.getMessage().startsWith("not a wrapper for"));
    }
}
