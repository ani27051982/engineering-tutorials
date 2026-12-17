package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.jdbc.errors.ErrorHandlingExample;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.H2Fixture;

/**
 * Unit tests for {@link ErrorHandlingExample}: classification by SQLState and vendor code (with
 * hand-made exceptions shaped like each driver's), the chain and the retry loop.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ErrorHandlingExampleTest {

    /** Unique violations as each database reports them. */
    @Test
    void uniqueViolationOnEveryDatabase() {
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("h2", "23505", 23505)));
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("postgresql", "23505", 0)));
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("mysql", "23000", 1062)));
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("oracle", "23000", 1)));
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("sqlserver constraint", "23000", 2627)));
        assertTrue(ErrorHandlingExample.isUniqueViolation(new SQLException("sqlserver index", "23000", 2601)));
    }

    /** Other class-23 errors are not unique violations (MySQL NOT NULL 1048, Oracle ORA-01400). */
    @Test
    void otherIntegrityErrorsAreNot() {
        assertFalse(ErrorHandlingExample.isUniqueViolation(new SQLException("mysql not null", "23000", 1048)));
        assertFalse(ErrorHandlingExample.isUniqueViolation(new SQLException("oracle not null", "23000", 1400)));
        assertFalse(ErrorHandlingExample.isUniqueViolation(new SQLException("pg fk", "23503", 0)));
    }

    /** Serialization failures and deadlocks are retryable; constraint violations are not. */
    @Test
    void retryable() {
        assertTrue(ErrorHandlingExample.isRetryable(new SQLException("serialization", "40001")));
        assertTrue(ErrorHandlingExample.isRetryable(new SQLException("pg deadlock", "40P01")));
        assertTrue(ErrorHandlingExample.isRetryable(new SQLException("ORA-00060", "61000", 60)));
        assertTrue(ErrorHandlingExample.isRetryable(new SQLException("ORA-08177", "72000", 8177)));
        assertTrue(ErrorHandlingExample.isRetryable(new SQLTransactionRollbackException("rollback")));
        assertFalse(ErrorHandlingExample.isRetryable(new SQLException("dup", "23505")));
    }

    /** The retry loop gives up after maxAttempts and rethrows the last error. */
    @Test
    void retryGivesUp() {
        List<String> log = new ArrayList<>();
        SQLException last = new SQLException("deadlock", "40001");
        SQLException thrown = assertThrows(SQLException.class, () -> ErrorHandlingExample.withRetry(2, attempt -> {
            throw last;
        }, log));
        assertSame(last, thrown);
        assertEquals(List.of("attempt 1 failed with SQLState 40001, retrying", "attempt 2 failed with SQLState 40001, giving up"), log);
    }

    /** SQLException's iterator walks getNextException links. */
    @Test
    void chainWalksNextExceptions() {
        SQLException top = new SQLException("top", "23000");
        top.setNextException(new SQLException("next", "23505"));
        assertEquals(List.of("SQLException 23000", "SQLException 23505"), ErrorHandlingExample.chain(top));
    }

    /** On H2 the real duplicate is a SQLIntegrityConstraintViolationException with 23505. */
    @Test
    void realDuplicateOnH2() throws SQLException {
        try (Connection conn = H2Fixture.freshBooks()) {
            SQLException e = ErrorHandlingExample.duplicateIsbn(conn);
            assertTrue(e instanceof java.sql.SQLIntegrityConstraintViolationException);
            assertTrue(ErrorHandlingExample.isUniqueViolation(e));
            BatchUpdateException batch = ErrorHandlingExample.batchWithDuplicate(conn);
            assertEquals(3, batch.getUpdateCounts().length);
        }
    }
}
