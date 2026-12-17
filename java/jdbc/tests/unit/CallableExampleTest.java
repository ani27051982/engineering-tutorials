package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.jdbc.callable.CallableExample;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link CallableExample} on H2, where the routines are Java aliases.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CallableExampleTest {

    private Connection conn;

    @BeforeEach
    void setUp() throws SQLException {
        conn = H2Fixture.freshBooks();
        CallableExample.installRoutines(conn, Databases.H2);
    }

    @AfterEach
    void tearDown() throws SQLException {
        conn.close();
    }

    /** The function returns price * stock. */
    @Test
    void bookValue() throws SQLException {
        assertEquals(new BigDecimal("450.00"), CallableExample.bookValue(conn, Databases.H2, Books.EFFECTIVE_JAVA));
        assertEquals(new BigDecimal("0.00"), CallableExample.bookValue(conn, Databases.H2, Books.REFACTORING));
    }

    /** The procedure raises the price and returns the new one. */
    @Test
    void raisePrice() throws SQLException {
        assertEquals(new BigDecimal("49.50"), CallableExample.raisePrice(conn, Databases.H2, Books.EFFECTIVE_JAVA, BigDecimal.TEN));
        assertEquals(new BigDecimal("49.50"), Books.findAll(conn).get(0).price());
    }

    /** Unknown ISBN: the function returns NULL rather than failing. */
    @Test
    void unknownIsbnGivesNull() throws SQLException {
        assertNull(CallableExample.bookValue(conn, Databases.H2, "nope"));
    }

    /** Error path: calling a routine that does not exist. */
    @Test
    void unknownProcedureFails() {
        assertThrows(SQLException.class, () -> {
            try (CallableStatement cs = conn.prepareCall("{call no_such_procedure()}")) {
                cs.execute();
            }
        });
    }

    /** Every database has DDL for both routines. */
    @Test
    void ddlExistsForEveryDatabase() {
        for (Databases db : Databases.values()) {
            assertFalse(CallableExample.routineDdl(db).isEmpty(), db.key());
        }
    }
}
