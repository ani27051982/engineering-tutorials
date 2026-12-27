package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.batch.BatchExample;
import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link BatchExample}: chunked batches, counts and generated keys.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BatchExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** A batch that does not divide evenly by the chunk size still inserts every row. */
    @Test
    void chunkedBatchInsertsEverything() throws SQLException {
        int[] counts = BatchExample.insertBatch(conn, BatchExample.generated(23), 10);
        assertEquals(23, counts.length);
        assertTrue(BatchExample.allSucceeded(counts));
        assertEquals(27, Books.count(conn));
        assertTrue(conn.getAutoCommit());
    }

    /** Error path: a failing row rolls the whole batch back. */
    @Test
    void failingRowRollsBackTheBatch() throws SQLException {
        List<Book> books = new ArrayList<>(BatchExample.generated(3));
        books.add(Books.SEED.get(0)); // duplicate ISBN
        assertThrows(BatchUpdateException.class, () -> BatchExample.insertBatch(conn, books, 10));
        assertEquals(4, Books.count(conn));
    }

    /** Error path: a failure that is no SQLException (here a null book) must not commit the chunks already sent. */
    @Test
    void unexpectedExceptionRollsBackTheChunksAlreadySent() throws SQLException {
        List<Book> books = new ArrayList<>(BatchExample.generated(3));
        books.add(null);
        assertThrows(NullPointerException.class, () -> BatchExample.insertBatch(conn, books, 1));
        assertEquals(4, Books.count(conn));
        assertTrue(conn.getAutoCommit());
    }

    /** -2 (SUCCESS_NO_INFO) is a success; -3 (EXECUTE_FAILED) is not. */
    @Test
    void countsInterpretation() {
        assertTrue(BatchExample.allSucceeded(new int[] {1, Statement.SUCCESS_NO_INFO, 0}));
        assertFalse(BatchExample.allSucceeded(new int[] {1, Statement.EXECUTE_FAILED}));
        assertEquals("3 rows: 1 x SUCCESS_NO_INFO (-2) 2 x 1", BatchExample.describe(new int[] {1, -2, 1}));
    }

    /** Generated keys come back for every row of a batch. */
    @Test
    void batchReturnsIds() throws SQLException {
        List<Long> ids = BatchExample.insertBatchReturningIds(conn, Databases.H2, BatchExample.generated(3));
        assertEquals(List.of(5L, 6L, 7L), ids);
    }

    /** Generated books have unique ISBNs. */
    @Test
    void generatedIsbnsAreUnique() {
        assertEquals(100, BatchExample.generated(100).stream().map(Book::isbn).distinct().count());
    }
}
