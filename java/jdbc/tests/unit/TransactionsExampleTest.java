package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.transactions.TransactionsExample;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link TransactionsExample}: commit, rollback, savepoints, isolation names.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TransactionsExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** A successful move changes both rows. */
    @Test
    void moveCommits() throws SQLException {
        TransactionsExample.moveStock(conn, Books.EFFECTIVE_JAVA, Books.REFACTORING, 4);
        assertEquals(6, Books.stock(conn, Books.EFFECTIVE_JAVA));
        assertEquals(4, Books.stock(conn, Books.REFACTORING));
    }

    /** Error path: too little stock rolls everything back. */
    @Test
    void insufficientStockRollsBack() throws SQLException {
        SQLException e = assertThrows(SQLException.class,
                () -> TransactionsExample.moveStock(conn, Books.REFACTORING, Books.EFFECTIVE_JAVA, 1));
        assertEquals("22003", e.getSQLState());
        assertEquals(0, Books.stock(conn, Books.REFACTORING));
        assertEquals(10, Books.stock(conn, Books.EFFECTIVE_JAVA));
    }

    /** Error path: the second update fails, so the first one is undone too. */
    @Test
    void missingTargetUndoesTheFirstUpdate() throws SQLException {
        assertThrows(SQLException.class, () -> TransactionsExample.moveStock(conn, Books.EFFECTIVE_JAVA, "nope", 2));
        assertEquals(10, Books.stock(conn, Books.EFFECTIVE_JAVA));
        assertTrue(conn.getAutoCommit());
    }

    /** Error path: an Error rolls back too; restoring auto-commit without a rollback would commit half the work. */
    @Test
    void errorRollsBackToo() throws SQLException {
        assertThrows(StackOverflowError.class, () -> TransactionsExample.inTransaction(conn, c -> {
            Books.insert(c, Book.of("Half done", null, "000-1", null, null, 0));
            throw new StackOverflowError("simulated");
        }));
        assertEquals(4, Books.count(conn));
        assertTrue(conn.getAutoCommit());
    }

    /** Error path: when the connection dies, the caller sees the first error, not the failed clean-up. */
    @Test
    @SuppressWarnings("try") // the connection only keeps the in-memory database alive
    void originalErrorSurvivesABrokenConnection() throws SQLException {
        SQLException original = new SQLException("connection reset (simulated)", "08006");
        try (Connection broken = Databases.H2.connect()) {
            SQLException seen = assertThrows(SQLException.class, () -> TransactionsExample.inTransaction(broken, c -> {
                c.close();
                throw original;
            }));
            assertSame(original, seen);
            assertEquals(1, seen.getSuppressed().length);
        }
    }

    /** Error path: a negative quantity would move stock backwards and skip the stock check. */
    @Test
    void quantityMustBePositive() throws SQLException {
        for (int quantity : new int[] {0, -5}) {
            assertThrows(IllegalArgumentException.class,
                    () -> TransactionsExample.moveStock(conn, Books.EFFECTIVE_JAVA, Books.REFACTORING, quantity));
        }
        assertEquals(10, Books.stock(conn, Books.EFFECTIVE_JAVA));
        assertEquals(0, Books.stock(conn, Books.REFACTORING));
    }

    /** Without a transaction the first update stays: the bug the lesson warns about. */
    @Test
    void autoCommitLosesStock() throws SQLException {
        assertFalse(TransactionsExample.moveStockWithoutTransaction(conn, Books.EFFECTIVE_JAVA, "nope", 2));
        assertEquals(8, Books.stock(conn, Books.EFFECTIVE_JAVA));
    }

    /** Rolling back to a savepoint keeps the work done before it. */
    @Test
    void savepointKeepsTheFirstInsert() throws SQLException {
        TransactionsExample.insertWithSavepoint(conn,
                Book.of("Kept", null, "000-1", null, null, 0), Book.of("Dropped", null, "000-2", null, null, 0));
        assertEquals(5, Books.count(conn));
        assertEquals("Kept", Books.findAll(conn).get(4).title());
    }

    /** Isolation constants have readable names; H2 defaults to READ COMMITTED. */
    @Test
    void isolationNames() throws SQLException {
        assertEquals("SERIALIZABLE", TransactionsExample.isolationName(Connection.TRANSACTION_SERIALIZABLE));
        assertEquals("default isolation: READ_COMMITTED", TransactionsExample.isolationReport(conn).get(0));
    }
}
