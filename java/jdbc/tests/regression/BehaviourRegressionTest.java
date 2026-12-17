package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.batch.BatchExample;
import com.tutorials.jdbc.callable.CallableExample;
import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.errors.ErrorHandlingExample;
import com.tutorials.jdbc.generatedkeys.GeneratedKeysExample;
import com.tutorials.jdbc.pooling.PoolingExample;
import com.tutorials.jdbc.statements.StatementsExample;
import com.tutorials.jdbc.transactions.TransactionsExample;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.TimeZone;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Regression suite, part 2: named tests for JDBC mistakes that are easy to (re)introduce. Each
 * test name says which bug it guards against. They run on H2.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** {@code ? / 100} can be integer division when the parameter type is unknown: 10% became 0%. */
    @Test
    void raisePriceIsNotZeroedByIntegerDivision() throws SQLException {
        try (Connection conn = H2Fixture.freshBooks()) {
            CallableExample.installRoutines(conn, Databases.H2);
            assertEquals(new BigDecimal("49.50"), CallableExample.raisePrice(conn, Databases.H2, Books.EFFECTIVE_JAVA, BigDecimal.TEN));
        }
    }

    /** Oracle returns NUMBER(10,2) values like 1.5; BigDecimal.equals would then fail against 1.50. */
    @Test
    void priceScaleIsNormalised() {
        assertEquals(new BigDecimal("1.50"), Books.money(new BigDecimal("1.5")));
        assertEquals(new BigDecimal("39.99"), Books.money(new BigDecimal("39.990")));
    }

    /** java.sql.Date round-trips through the JVM zone; LocalDate must not move by a day when it changes. */
    @Test
    void localDateDoesNotShiftWithTheJvmTimeZone() throws SQLException {
        TimeZone original = TimeZone.getDefault();
        try (Connection conn = H2Fixture.freshBooks()) {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati")); // UTC+14
            Books.insert(conn, Book.of("Zone Test", null, "000-1", null, LocalDate.of(2024, 2, 29), 0));
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Pago_Pago")); // UTC-11
            Book read = Books.findAll(conn).get(4);
            assertEquals(LocalDate.of(2024, 2, 29), read.published());
        } finally {
            TimeZone.setDefault(original);
        }
    }

    /** A comment-style payload ("--") must not get through the prepared statement either. */
    @Test
    void commentInjectionIsHarmless() throws SQLException {
        try (Connection conn = H2Fixture.freshBooks()) {
            assertEquals(List.of(), StatementsExample.findByTitle(conn, "' OR 1=1 --"));
        }
    }

    /** A failed transaction must hand the connection back with auto-commit on (pools reuse it). */
    @Test
    @SuppressWarnings("try") // the connection only keeps the in-memory database alive
    void failedTransactionRestoresAutoCommit() throws SQLException {
        try (Connection ignored = H2Fixture.freshBooks();
             HikariDataSource pool = new HikariDataSource(PoolingExample.config(Databases.H2, 1, 1000, 0))) {
            try (Connection conn = pool.getConnection()) {
                try {
                    TransactionsExample.moveStock(conn, Books.REFACTORING, Books.CLEAN_CODE, 5);
                } catch (SQLException expected) {
                    // not enough stock
                }
            }
            try (Connection conn = pool.getConnection()) { // the same physical connection
                assertTrue(conn.getAutoCommit());
                assertEquals(0, Books.stock(conn, Books.REFACTORING));
            }
        }
    }

    /** SUCCESS_NO_INFO (-2), what rewritten batches report, must count as success. */
    @Test
    void successNoInfoIsSuccess() {
        assertTrue(BatchExample.allSucceeded(new int[] {Statement.SUCCESS_NO_INFO, Statement.SUCCESS_NO_INFO}));
    }

    /** MySQL/Oracle report NOT NULL violations with the same 23000 as duplicates: only the vendor code tells them apart. */
    @Test
    void notNullViolationIsNotTakenForADuplicate() {
        assertFalse(ErrorHandlingExample.isUniqueViolation(new SQLException("Column 'title' cannot be null", "23000", 1048)));
    }

    /** Recreating the table restarts the identity at 1, so demos and tests see the same ids. */
    @Test
    void resetRestartsIdentity() throws SQLException {
        try (Connection conn = H2Fixture.freshBooks()) {
            GeneratedKeysExample.insertReturningId(conn, Book.of("x", null, "000-1", null, null, 0));
            Books.reset(conn, Databases.H2);
            assertEquals(5L, GeneratedKeysExample.insertReturningId(conn, Book.of("y", null, "000-2", null, null, 0)).id());
        }
    }
}
