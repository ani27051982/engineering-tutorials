package support;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Shared setup for the unit tests: they always run on H2 in memory (whatever {@code DB} says),
 * each starting from the four seed books.
 *
 * @author Animesh Kumar Dubey
 */
public final class H2Fixture {

    private H2Fixture() {
    }

    /**
     * Opens an H2 connection with a freshly reset {@code books} table. Close it after the test.
     *
     * @return the connection
     * @throws SQLException if H2 fails
     */
    public static Connection freshBooks() throws SQLException {
        Connection conn = Databases.H2.connect();
        Books.reset(conn, Databases.H2);
        return conn;
    }
}
