package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.metadata.MetadataExample;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link MetadataExample} on H2.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetadataExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** H2 stores unquoted names upper case, so the lookup must too. */
    @Test
    void storedNameFollowsTheDatabase() throws SQLException {
        assertEquals("BOOKS", MetadataExample.storedName(conn.getMetaData(), "books"));
        assertEquals(List.of("BOOKS"), MetadataExample.findTables(conn, "books"));
        assertEquals(List.of(), MetadataExample.findTables(conn, "no_such_table"));
    }

    /** Seven columns, in table order, with nullability. */
    @Test
    void columns() throws SQLException {
        List<String> columns = MetadataExample.describeColumns(conn, "books");
        assertEquals(7, columns.size());
        assertEquals("id BIGINT NOT NULL auto-increment", columns.get(0));
        assertEquals("price DECIMAL(10,2) NULL", columns.get(4));
    }

    /** Primary key and the unique ISBN constraint. */
    @Test
    void keys() throws SQLException {
        assertEquals(List.of("primary key: id", "unique: isbn"), MetadataExample.keys(conn, "books"));
    }

    /** ResultSetMetaData maps SQL types to Java classes. */
    @Test
    void queryDescription() throws SQLException {
        List<String> lines = MetadataExample.describeQuery(conn, "SELECT price, published FROM books");
        assertEquals("price: DECIMAL -> java.math.BigDecimal", lines.get(0));
        assertTrue(lines.get(1).startsWith("published: DATE"));
    }

    /** The facts list names the product. */
    @Test
    void facts() throws SQLException {
        assertTrue(MetadataExample.databaseFacts(conn).get(0).startsWith("product: H2 "));
    }
}
