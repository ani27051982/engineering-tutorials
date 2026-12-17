package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.resultsets.ResultSetExample;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link ResultSetExample}: mapping, NULLs, scrolling and fetch size.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ResultSetExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** The generic query helper binds parameters and maps every row to a record. */
    @Test
    void queryMapsRowsToRecords() throws SQLException {
        List<Book> books = ResultSetExample.query(conn, "SELECT " + Books.COLUMNS + " FROM books WHERE stock >= ? ORDER BY id",
                Books::map, 7);
        assertEquals(List.of("Effective Java", "Clean Code"), books.stream().map(Book::title).toList());
        assertEquals(new BigDecimal("45.00"), books.get(0).price());
        assertEquals(1L, books.get(0).id());
    }

    /** getDouble returns 0.0 for NULL; wasNull tells the two apart. */
    @Test
    void wasNullDetectsNull() throws SQLException {
        Books.insert(conn, Book.of("No Price", null, "000-1", null, null, 0));
        List<String> lines = ResultSetExample.query(conn, "SELECT title, price FROM books WHERE isbn = ?",
                ResultSetExample::priceLine, "000-1");
        assertEquals(List.of("No Price: NULL (getDouble returned 0.0)"), lines);
    }

    /** H2 supports updatable scroll-insensitive result sets, and the update reaches the table. */
    @Test
    void scrollAndUpdateChangesThePrice() throws SQLException {
        assertEquals(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSetExample.updatableScrollType(conn));
        List<String> log = new ArrayList<>();
        ResultSetExample.scrollAndUpdate(conn, Books.CLEAN_CODE, new BigDecimal("29.99"), log);
        assertEquals("last() -> row 4: Refactoring", log.get(1));
        assertEquals(new BigDecimal("29.99"), Books.findAll(conn).get(2).price());
    }

    /** Reading with a fetch size returns every row and restores auto-commit. */
    @Test
    void fetchSizeReadsEverythingAndRestoresAutoCommit() throws SQLException {
        assertEquals(4, ResultSetExample.readWithFetchSize(conn, 1));
        assertTrue(conn.getAutoCommit());
    }

    /** The capability report has one line per result-set type. */
    @Test
    void capabilitiesListsThreeTypes() throws SQLException {
        assertEquals(3, ResultSetExample.capabilities(conn).size());
    }
}
