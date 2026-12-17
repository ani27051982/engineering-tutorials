package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.batch.BatchExample;
import com.tutorials.jdbc.callable.CallableExample;
import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.errors.ErrorHandlingExample;
import com.tutorials.jdbc.generatedkeys.GeneratedKeysExample;
import com.tutorials.jdbc.metadata.MetadataExample;
import com.tutorials.jdbc.pooling.PoolingExample;
import com.tutorials.jdbc.resultsets.ResultSetExample;
import com.tutorials.jdbc.statements.StatementsExample;
import com.tutorials.jdbc.transactions.TransactionsExample;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration: the lessons working together as a tiny bookstore, through a HikariCP pool, on
 * the database chosen by {@code DB} / {@code -Ddb} (H2 when neither is set). Tagged
 * {@code database}, so {@code make test-db DB=oracle} runs exactly these against Oracle.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@Tag("database")
class BookstoreIntegrationTest {

    private static final Databases DB = Databases.current();
    private static HikariDataSource pool;

    @BeforeAll
    static void openPool() throws SQLException {
        DB.ensureNamespace();
        pool = new HikariDataSource(PoolingExample.config(DB, 4, 5000, 0));
    }

    @AfterAll
    static void closePool() {
        pool.close();
    }

    @BeforeEach
    void reset() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            Books.reset(conn, DB);
        }
    }

    /** Batch insert (lesson 5), then read back and map (lesson 3) through the pool (lesson 9). */
    @Test
    void batchThenQuery() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            int[] counts = BatchExample.insertBatch(conn, BatchExample.generated(200), 64);
            assertTrue(BatchExample.allSucceeded(counts));
            List<Book> cheap = ResultSetExample.query(conn,
                    "SELECT " + Books.COLUMNS + " FROM books WHERE isbn LIKE ? AND stock = ? ORDER BY isbn",
                    Books::map, "999-%", 0);
            assertEquals(28, cheap.size()); // i % 7 == 0 for i in 1..200
            assertEquals(new BigDecimal("10.00"), cheap.get(0).price());
            assertEquals(LocalDate.of(2020, 1, 8), cheap.get(0).published());
        }
    }

    /** The driver's batch flag (rewrite / bulk copy) gives the same rows. */
    @Test
    void batchWithDriverFlag() throws SQLException {
        int[] counts = BatchExample.insertBatchWithDriverFlag(DB, BatchExample.generated(50));
        assertEquals(50, counts.length);
        assertTrue(BatchExample.allSucceeded(counts));
        try (Connection conn = pool.getConnection()) {
            assertEquals(54, Books.count(conn));
        }
    }

    /** Generated keys from a batch and from single inserts follow on from the seed rows. */
    @Test
    void generatedKeys() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            Book book = GeneratedKeysExample.insertReturningId(conn, Book.of("One", null, "000-1", null, null, 0));
            assertEquals(5L, book.id());
            assertEquals(List.of(6L, 7L, 8L), BatchExample.insertBatchReturningIds(conn, DB, BatchExample.generated(3)));
        }
    }

    /** Statements, transactions and the stored routines agree with each other. */
    @Test
    void sellRaiseAndValue() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            assertEquals(4, StatementsExample.findByTitleUnsafe(conn, StatementsExample.INJECTION).size());
            assertEquals(List.of(), StatementsExample.findByTitle(conn, StatementsExample.INJECTION));

            TransactionsExample.moveStock(conn, Books.CLEAN_CODE, Books.REFACTORING, 7);
            assertThrows(SQLException.class, () -> TransactionsExample.moveStock(conn, Books.CLEAN_CODE, Books.REFACTORING, 1));
            assertEquals(7, Books.stock(conn, Books.REFACTORING));

            CallableExample.installRoutines(conn, DB);
            assertEquals(new BigDecimal("51.98"), CallableExample.raisePrice(conn, DB, Books.REFACTORING, BigDecimal.TEN));
            assertEquals(new BigDecimal("363.86"), CallableExample.bookValue(conn, DB, Books.REFACTORING));
        }
    }

    /** Errors are classified the same way on every database. */
    @Test
    void errorsAreClassified() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            assertTrue(ErrorHandlingExample.isUniqueViolation(ErrorHandlingExample.duplicateIsbn(conn)));
            SQLException batch = ErrorHandlingExample.batchWithDuplicate(conn);
            boolean found = false;
            for (Throwable t : batch) {
                found |= t instanceof SQLException s && ErrorHandlingExample.isUniqueViolation(s);
            }
            assertTrue(found, "no unique violation in " + ErrorHandlingExample.chain(batch));
        }
    }

    /** Metadata finds the table in this module's namespace, in the stored identifier case. */
    @Test
    void metadataSeesTheTable() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            assertEquals(1, MetadataExample.findTables(conn, "books").size());
            assertEquals(7, MetadataExample.describeColumns(conn, "books").size());
            assertTrue(MetadataExample.keys(conn, "books").contains("unique: isbn"));
        }
    }

    /** Savepoints work inside a pooled connection, and the connection goes back with auto-commit on. */
    @Test
    void savepointThroughThePool() throws SQLException {
        try (Connection conn = pool.getConnection()) {
            TransactionsExample.insertWithSavepoint(conn,
                    Book.of("Kept", null, "000-1", null, null, 0), Book.of("Dropped", null, "000-2", null, null, 0));
            assertEquals(5, Books.count(conn));
            assertTrue(conn.getAutoCommit());
        }
    }
}
