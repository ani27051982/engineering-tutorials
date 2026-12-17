package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.statements.StatementsExample;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link StatementsExample}: the injection, its fix, NULLs and dates.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StatementsExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** The crafted title turns the WHERE clause into "always true" on a plain Statement. */
    @Test
    void injectionLeaksEveryRow() throws SQLException {
        assertEquals(4, StatementsExample.findByTitleUnsafe(conn, StatementsExample.INJECTION).size());
    }

    /** The same input bound as a parameter matches nothing. */
    @Test
    void preparedStatementIsImmune() throws SQLException {
        assertEquals(List.of(), StatementsExample.findByTitle(conn, StatementsExample.INJECTION));
        assertEquals(List.of("Clean Code"), StatementsExample.findByTitle(conn, "Clean Code"));
    }

    /** Error path: an apostrophe in real data is a syntax error for the concatenated SQL. */
    @Test
    void apostropheBreaksConcatenation() throws SQLException {
        Books.insert(conn, Book.of("Don't Make Me Think", null, "978-0321965516", null, null, 1));
        assertThrows(SQLException.class, () -> StatementsExample.findByTitleUnsafe(conn, "Don't Make Me Think"));
        assertEquals(List.of("Don't Make Me Think"), StatementsExample.findByTitle(conn, "Don't Make Me Think"));
    }

    /** setNull stores SQL NULL, which reads back as Java null. */
    @Test
    void setNullRoundTrips() throws SQLException {
        assertEquals(1, StatementsExample.setPrice(conn, List.of(Books.CLEAN_CODE), null));
        Book cleanCode = Books.findAll(conn).get(2);
        assertNull(cleanCode.price());
    }

    /** LocalDate parameters select by DATE. */
    @Test
    void localDateRange() throws SQLException {
        assertEquals(List.of("Effective Java", "Refactoring"),
                StatementsExample.publishedBetween(conn, LocalDate.of(2018, 1, 1), LocalDate.of(2018, 12, 31)));
    }

    /** An UPDATE that matches no row is not an error: it returns 0. */
    @Test
    void updateOfUnknownRowCountsZero() throws SQLException {
        assertEquals(0, StatementsExample.setPrice(conn, List.of("nope"), BigDecimal.ONE));
    }
}
