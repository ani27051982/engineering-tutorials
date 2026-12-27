package com.tutorials.jdbc.errors;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lesson 10: handling {@link SQLException}.
 *
 * <p>Every {@code SQLException} carries three things:
 * <ul>
 *   <li>{@link SQLException#getSQLState()}: a five-character code from the SQL standard (and
 *       X/Open). The first two characters are the class: {@code 23} integrity constraint
 *       violation, {@code 40} transaction rollback, {@code 08} connection error, {@code 42}
 *       syntax error or access rule violation. Portable, but coarse.</li>
 *   <li>{@link SQLException#getErrorCode()}: the vendor's own number, precise but different on
 *       every database (MySQL 1062, Oracle 1 for ORA-00001, SQL Server 2627/2601; PostgreSQL
 *       reports 0 and puts all the detail in the SQLState).</li>
 *   <li>A chain: {@link SQLException#getNextException()} for several errors from one call (a batch,
 *       PostgreSQL and H2 use it) and {@link Throwable#getCause()} (MySQL uses it). A
 *       {@code SQLException} is {@code Iterable<Throwable>} and its iterator walks both.</li>
 * </ul>
 *
 * <p>Since JDBC 4.0 there are subclasses such as {@link SQLIntegrityConstraintViolationException}
 * and {@link SQLTransientException}, but not every driver uses them: PostgreSQL's
 * {@code PSQLException} and SQL Server's {@code SQLServerException} are plain {@code SQLException}s.
 * So classify by SQLState and vendor code ({@link #isUniqueViolation}), not by exception type.
 *
 * <p><b>Retrying.</b> Deadlocks and serialization failures are not bugs: under concurrency the
 * database aborts one transaction so the others can go on, and the right reaction is to run the
 * <i>whole transaction</i> again (not just the failed statement, whose earlier reads may be stale).
 * Retry a few times with a growing, jittered delay, and make sure the work is safe to repeat.
 * SQLState {@code 40001} means "serialization failure" on H2, PostgreSQL, MySQL and SQL Server (all
 * but PostgreSQL also use it for deadlocks); PostgreSQL reports deadlocks as {@code 40P01}. Oracle
 * does not use class 40: check its vendor codes ORA-00060 (deadlock, SQLState 61000) and ORA-08177
 * (cannot serialize, SQLState 72000). Errors such as a unique violation will
 * fail again on every retry, so they must not be retried.
 *
 * @author Animesh Kumar Dubey
 */
public final class ErrorHandlingExample {

    /** Vendor error codes for a duplicate key, per database (H2 uses the SQLState as its code). */
    public static final Map<Databases, Set<Integer>> UNIQUE_VIOLATION_CODES = Map.of(
            Databases.H2, Set.of(23505),
            Databases.POSTGRESQL, Set.of(0),
            Databases.MYSQL, Set.of(1062),
            Databases.ORACLE, Set.of(1),
            Databases.SQLSERVER, Set.of(2627, 2601));

    /**
     * Work that may be retried.
     *
     * @param <T> the result type
     */
    @FunctionalInterface
    public interface SqlWork<T> {
        /**
         * @param attempt 1 for the first try, 2 for the first retry, ...
         * @return the result
         * @throws SQLException on failure
         */
        T run(int attempt) throws SQLException;
    }

    private ErrorHandlingExample() {
    }

    /**
     * Whether {@code e} reports a unique-key (or primary-key) violation, on any of the five
     * databases. SQLState 23505 is the standard's code (PostgreSQL, H2); MySQL, Oracle and SQL
     * Server report the broader 23000, which also covers NOT NULL and foreign-key violations, so
     * the vendor code decides.
     *
     * @param e the exception
     * @return {@code true} for a duplicate key
     */
    public static boolean isUniqueViolation(SQLException e) {
        String state = e.getSQLState();
        if ("23505".equals(state)) {
            return true;
        }
        if (!"23000".equals(state)) {
            return false;
        }
        int code = e.getErrorCode();
        return code == 1062 || code == 1 || code == 2627 || code == 2601;
    }

    /**
     * Whether retrying the whole transaction may succeed: a serialization failure or deadlock.
     *
     * @param e the exception
     * @return {@code true} if it is worth retrying
     */
    public static boolean isRetryable(SQLException e) {
        String state = e.getSQLState();
        return e instanceof SQLTransactionRollbackException
                || "40001".equals(state)                       // serialization failure (all but Oracle)
                || "40P01".equals(state)                       // PostgreSQL deadlock
                || e.getErrorCode() == 60 && "61000".equals(state)    // Oracle ORA-00060 deadlock
                || e.getErrorCode() == 8177;                   // Oracle ORA-08177 cannot serialize
    }

    /**
     * Runs {@code work} up to {@code maxAttempts} times while it fails with a retryable error.
     * A real implementation would sleep between attempts (exponential backoff with jitter) and
     * roll back the failed transaction before the next one.
     *
     * @param maxAttempts the most attempts, at least 1
     * @param work the transaction to run
     * @param log receives one line per attempt
     * @param <T> the result type
     * @return the result of the first successful attempt
     * @throws SQLException the last error, if it is not retryable or every attempt failed
     */
    public static <T> T withRetry(int maxAttempts, SqlWork<T> work, List<String> log) throws SQLException {
        for (int attempt = 1; ; attempt++) {
            try {
                T result = work.run(attempt);
                log.add("attempt " + attempt + " succeeded");
                return result;
            } catch (SQLException e) {
                boolean retry = isRetryable(e) && attempt < maxAttempts;
                log.add("attempt " + attempt + " failed with SQLState " + e.getSQLState()
                        + (retry ? ", retrying" : isRetryable(e) ? ", giving up" : ", not retryable"));
                if (!retry) {
                    throw e;
                }
            }
        }
    }

    /**
     * Describes the exception chain of {@code e}, using {@code SQLException}'s own iterator.
     *
     * @param e the exception
     * @return one {@code "Class SQLState"} entry per link
     */
    public static List<String> chain(SQLException e) {
        List<String> links = new ArrayList<>();
        for (Throwable t : e) {
            links.add(t.getClass().getSimpleName() + (t instanceof SQLException s ? " " + s.getSQLState() : ""));
        }
        return links;
    }

    /**
     * Inserts a book whose ISBN already exists and returns the exception.
     *
     * @param conn an open connection to a freshly reset {@code books} table
     * @return the duplicate-key exception
     */
    public static SQLException duplicateIsbn(Connection conn) {
        try {
            Books.insert(conn, Book.of("Effective Java (copy)", "Joshua Bloch", Books.EFFECTIVE_JAVA, "45.00", LocalDate.of(2018, 1, 6), 1));
        } catch (SQLException e) {
            return e;
        }
        throw new IllegalStateException("the unique constraint did not fire");
    }

    /**
     * Runs a batch of three inserts whose middle row duplicates an existing ISBN.
     *
     * @param conn an open connection to a freshly reset {@code books} table
     * @return the batch exception
     * @throws SQLException if something other than a batch failure happens
     */
    public static BatchUpdateException batchWithDuplicate(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO books (title, author, isbn, price, published, stock) VALUES (?, ?, ?, ?, ?, ?)")) {
            for (String isbn : List.of("111-0000000001", Books.CLEAN_CODE, "111-0000000002")) {
                Books.bind(ps, Book.of("Batch " + isbn, null, isbn, null, null, 0));
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (BatchUpdateException e) {
            return e;
        }
        throw new IllegalStateException("the batch did not fail");
    }

    /**
     * Prints the walkthrough on the database chosen by {@link Databases#current()}.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        demo(out, Databases.current());
    }

    /**
     * Prints the walkthrough on one database.
     *
     * @param out where to print
     * @param db the database to use
     */
    public static void demo(PrintStream out, Databases db) {
        out.println("== Lesson 10: error handling (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);

            SQLException dup = duplicateIsbn(conn);
            out.println("duplicate ISBN on " + db.key() + ":");
            out.println("  exception: " + dup.getClass().getSimpleName()
                    + ", is SQLIntegrityConstraintViolationException: " + (dup instanceof SQLIntegrityConstraintViolationException));
            out.println("  SQLState " + dup.getSQLState() + " (class " + dup.getSQLState().substring(0, 2)
                    + "), vendor code " + dup.getErrorCode() + ", message names the constraint: "
                    + dup.getMessage().toLowerCase(java.util.Locale.ROOT).contains("uk_books_isbn"));
            out.println("  isUniqueViolation: " + isUniqueViolation(dup));
            out.println("unique-violation codes by database (SQLState, vendor code):");
            out.println("  h2 23505/23505, postgresql 23505/0, mysql 23000/1062, oracle 23000/1 (ORA-00001), sqlserver 23000/2627 or 2601");

            BatchUpdateException batch = batchWithDuplicate(conn);
            out.println("batch with a duplicate in the middle:");
            out.println("  update counts: " + Arrays.toString(batch.getUpdateCounts())
                    + " (-3 = EXECUTE_FAILED; drivers differ on whether later rows still run)");
            out.println("  chain: " + chain(batch));
            out.println("  cause found by walking the chain is a unique violation: " + isUniqueViolation(firstSql(batch)));

            out.println("retrying a transaction:");
            List<String> log = new ArrayList<>();
            String result = withRetry(3, attempt -> {
                if (attempt < 3) {
                    // Simulates what the database sends when it picks this transaction as a deadlock victim.
                    throw new SQLTransactionRollbackException("deadlock detected (simulated)", "40001");
                }
                return Books.count(conn) + " books";
            }, log);
            log.forEach(line -> out.println("  " + line));
            out.println("  result: " + result);

            log.clear();
            try {
                withRetry(3, attempt -> {
                    throw duplicateIsbn(conn);
                }, log);
            } catch (SQLException e) {
                log.forEach(line -> out.println("  " + line));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first SQLException in the chain that is not the batch wrapper itself (or the wrapper). */
    private static SQLException firstSql(BatchUpdateException batch) {
        for (Throwable t : batch) {
            if (t != batch && t instanceof SQLException s) {
                return s;
            }
        }
        return batch;
    }

    /**
     * Runs the demo on the console; pass {@code -Ddb=postgresql} (or set {@code DB}) to use a
     * real database.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
