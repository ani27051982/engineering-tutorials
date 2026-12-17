package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.generatedkeys.GeneratedKeysExample;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link GeneratedKeysExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GeneratedKeysExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** Ids continue after the four seed rows. */
    @Test
    void returnsTheNewId() throws SQLException {
        assertEquals(5L, GeneratedKeysExample.insertReturningId(conn, Book.of("A", null, "000-1", null, null, 0)).id());
        assertEquals(6L, GeneratedKeysExample.insertReturningId(conn, Book.of("B", null, "000-2", null, null, 0)).id());
    }

    /** H2's RETURN_GENERATED_KEYS gives just the ID column. */
    @Test
    void returnGeneratedKeysOnH2() throws SQLException {
        assertEquals(List.of("ID=5"), GeneratedKeysExample.whatReturnGeneratedKeysGives(conn, Book.of("A", null, "000-1", null, null, 0)));
    }

    /** The id column definition is read from each dialect's DDL. */
    @Test
    void idColumnPerDatabase() {
        assertEquals("id BIGINT AUTO_INCREMENT PRIMARY KEY", GeneratedKeysExample.idColumn(Databases.MYSQL));
        assertEquals("id BIGINT IDENTITY(1,1) PRIMARY KEY", GeneratedKeysExample.idColumn(Databases.SQLSERVER));
    }
}
