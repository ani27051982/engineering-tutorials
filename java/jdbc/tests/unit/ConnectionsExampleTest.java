package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.connections.ConnectionsExample;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link ConnectionsExample}: driver discovery, URL routing, both ways to connect
 * and the closing order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConnectionsExampleTest {

    /** All five drivers register themselves through the ServiceLoader. */
    @Test
    void allFiveDriversAreRegistered() {
        assertEquals(List.of("com.microsoft.sqlserver.jdbc.SQLServerDriver", "com.mysql.cj.jdbc.Driver",
                "oracle.jdbc.OracleDriver", "org.h2.Driver", "org.postgresql.Driver"), ConnectionsExample.registeredDrivers());
    }

    /** DriverManager routes each URL to the driver whose prefix it has (no connection is made). */
    @Test
    void eachUrlFindsItsDriver() throws SQLException {
        for (Databases db : Databases.values()) {
            assertEquals(db.driverClassName(), ConnectionsExample.driverFor(db.url()), db.key());
        }
    }

    /** Error path: no driver accepts the URL, SQLState 08001. */
    @Test
    void unknownUrlHasNoDriver() {
        SQLException e = assertThrows(SQLException.class, () -> ConnectionsExample.driverFor("jdbc:nosuchdb://x"));
        assertEquals("08001", e.getSQLState());
    }

    /** DriverManager and DataSource reach the same data. */
    @Test
    @SuppressWarnings("try") // the connection only keeps the in-memory database alive
    void bothWaysCountTheSameBooks() throws SQLException {
        try (Connection ignored = H2Fixture.freshBooks()) {
            assertEquals(4, ConnectionsExample.countWithDriverManager(Databases.H2));
            assertEquals(4, ConnectionsExample.countWithDataSource(Databases.H2.dataSource()));
        }
    }

    /** try-with-resources closes in reverse order of opening. */
    @Test
    @SuppressWarnings("try") // the connection only keeps the in-memory database alive
    void closesResultSetThenStatementThenConnection() throws SQLException {
        List<String> log = new ArrayList<>();
        try (Connection ignored = H2Fixture.freshBooks()) {
            try (Connection conn = ConnectionsExample.traced(Databases.H2.connect(), log);
                 PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM books");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
            }
        }
        assertEquals(List.of("closed ResultSet", "closed PreparedStatement", "closed Connection"), log);
    }
}
