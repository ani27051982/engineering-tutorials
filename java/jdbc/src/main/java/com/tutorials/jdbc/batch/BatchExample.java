package com.tutorials.jdbc.batch;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.stream.IntStream;

/**
 * Lesson 5: batch inserts.
 *
 * <p>Inserting rows one {@code executeUpdate()} at a time costs one network round trip per row.
 * {@code addBatch()} queues a set of parameters and {@code executeBatch()} sends them together.
 * Two more things make a batch fast:
 * <ul>
 *   <li>run it inside a transaction (auto-commit off), so the database does not flush its log
 *       after every row, and commit once;</li>
 *   <li>for very large loads, call {@code executeBatch()} every few hundred or thousand rows, so
 *       the driver does not hold millions of parameter sets in memory.</li>
 * </ul>
 *
 * <p><b>Driver flags.</b> Some drivers still send one INSERT per queued row unless told otherwise
 * ({@link Databases#batchProperties()}):
 * <ul>
 *   <li>MySQL: {@code rewriteBatchedStatements=true} rewrites the batch into multi-row
 *       {@code INSERT ... VALUES (...), (...)} statements;</li>
 *   <li>PostgreSQL: {@code reWriteBatchedInserts=true} does the same;</li>
 *   <li>SQL Server: {@code useBulkCopyForBatchInsert=true} sends the batch through the bulk copy
 *       API (only for a plain {@code INSERT INTO t (cols) VALUES (?, ...)});</li>
 *   <li>Oracle and H2 batch efficiently by default.</li>
 * </ul>
 *
 * <p><b>Return counts.</b> {@code executeBatch()} returns one int per queued row: the row count,
 * or {@link Statement#SUCCESS_NO_INFO} (-2) when the driver knows the row succeeded but not how
 * many rows it touched (typical after a rewrite), or {@link Statement#EXECUTE_FAILED} (-3) in a
 * {@link java.sql.BatchUpdateException}. Treat {@code -2} as success.
 *
 * @author Animesh Kumar Dubey
 */
public final class BatchExample {

    private static final String INSERT =
            "INSERT INTO books (title, author, isbn, price, published, stock) VALUES (?, ?, ?, ?, ?, ?)";

    private BatchExample() {
    }

    /**
     * {@code count} made-up books with ISBNs {@code 999-0000000001} upwards.
     *
     * @param count how many
     * @return the books
     */
    public static List<Book> generated(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> Book.of(String.format("Generated Book %04d", i), "Batch Author",
                        String.format("999-%010d", i), "10.00", LocalDate.of(2020, 1, 1).plusDays(i), i % 7))
                .toList();
    }

    /**
     * Inserts {@code books} in one transaction, calling {@code executeBatch()} every
     * {@code chunkSize} rows.
     *
     * @param conn an open connection (its auto-commit mode is restored afterwards)
     * @param books the rows
     * @param chunkSize rows per {@code executeBatch()} call
     * @return the update counts of every row, in order
     * @throws SQLException on a database error (the whole insert is rolled back)
     */
    public static int[] insertBatch(Connection conn, List<Book> books, int chunkSize) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        int[] all = new int[0];
        try (PreparedStatement ps = conn.prepareStatement(INSERT)) {
            int queued = 0;
            for (Book book : books) {
                Books.bind(ps, book);
                ps.addBatch();
                if (++queued % chunkSize == 0) {
                    all = concat(all, ps.executeBatch());
                }
            }
            if (queued % chunkSize != 0) {
                all = concat(all, ps.executeBatch()); // the last, partial chunk
            }
            conn.commit();
            return all;
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    /**
     * Inserts a batch and returns the generated ids. Name the key column ({@code new String[] {"id"}})
     * rather than {@code RETURN_GENERATED_KEYS}: that is portable, Oracle included (lesson 6).
     *
     * <p>Microsoft's driver cannot return generated keys from {@code executeBatch()} ("The
     * statement must be executed before any results can be obtained"), so on SQL Server this falls
     * back to one {@code executeUpdate()} per row. A multi-row {@code INSERT ... OUTPUT INSERTED.id}
     * is the set-based alternative there.
     *
     * @param conn an open connection
     * @param db the database, to pick the SQL Server fallback
     * @param books the rows
     * @return the generated ids, in insertion order
     * @throws SQLException on a database error
     */
    public static List<Long> insertBatchReturningIds(Connection conn, Databases db, List<Book> books) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(INSERT, new String[] {"id"})) {
            if (db == Databases.SQLSERVER) {
                for (Book book : books) {
                    Books.bind(ps, book);
                    ps.executeUpdate();
                    readKeys(ps, ids);
                }
                return ids;
            }
            for (Book book : books) {
                Books.bind(ps, book);
                ps.addBatch();
            }
            ps.executeBatch();
            readKeys(ps, ids);
        }
        return ids;
    }

    private static void readKeys(PreparedStatement ps, List<Long> ids) throws SQLException {
        try (ResultSet keys = ps.getGeneratedKeys()) {
            while (keys.next()) {
                ids.add(keys.getLong(1));
            }
        }
    }

    /**
     * Opens a connection with the database's batch flag ({@link Databases#batchProperties()})
     * passed as driver properties, and inserts {@code books} through it. Shows that driver
     * properties can be given as a {@link Properties} object instead of URL parameters.
     *
     * @param db the database
     * @param books the rows
     * @return the update counts
     * @throws SQLException on a database error
     */
    public static int[] insertBatchWithDriverFlag(Databases db, List<Book> books) throws SQLException {
        Properties props = new Properties();
        props.putAll(db.batchProperties());
        props.setProperty("user", db.user());
        props.setProperty("password", db.password());
        db.ensureNamespace();
        try (Connection conn = DriverManager.getConnection(db.url(), props)) {
            return insertBatch(conn, books, 500);
        }
    }

    /**
     * Summarises update counts, for example {@code "3 rows: 3 x 1"} or
     * {@code "3 rows: 3 x SUCCESS_NO_INFO (-2)"}.
     *
     * @param counts the counts from {@code executeBatch()}
     * @return the summary
     */
    public static String describe(int[] counts) {
        StringBuilder sb = new StringBuilder(counts.length + " rows:");
        Arrays.stream(counts).boxed().distinct().sorted().forEach(c -> {
            long n = Arrays.stream(counts).filter(x -> x == c).count();
            String name = switch (c) {
                case Statement.SUCCESS_NO_INFO -> "SUCCESS_NO_INFO (-2)";
                case Statement.EXECUTE_FAILED -> "EXECUTE_FAILED (-3)";
                default -> String.valueOf(c);
            };
            sb.append(' ').append(n).append(" x ").append(name);
        });
        return sb.toString();
    }

    /**
     * @param counts update counts from {@code executeBatch()}
     * @return {@code true} if every row succeeded (a count of 0 or more, or SUCCESS_NO_INFO)
     */
    public static boolean allSucceeded(int[] counts) {
        return Arrays.stream(counts).allMatch(c -> c >= 0 || c == Statement.SUCCESS_NO_INFO);
    }

    private static int[] concat(int[] a, int[] b) {
        int[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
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
        out.println("== Lesson 5: batch inserts (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
            List<Book> thousand = generated(1000);

            int[] counts = insertBatch(conn, thousand, 250);
            out.println("1000 rows, executeBatch every 250 rows, one commit -> " + describe(counts)
                    + ", all succeeded: " + allSucceeded(counts));
            out.println("books now: " + Books.count(conn));

            Books.reset(conn, db);
            Properties flags = db.batchProperties();
            out.println("driver batch flag for " + db.key() + ": " + (flags.isEmpty() ? "(none needed)" : flags));
            int[] flagged = insertBatchWithDriverFlag(db, thousand.subList(0, 3));
            out.println("3 rows with that flag -> " + describe(flagged) + ", all succeeded: " + allSucceeded(flagged));

            List<Long> ids = insertBatchReturningIds(conn, db, thousand.subList(3, 6));
            out.println("generated keys from a batch of 3 -> " + ids.size() + " ids, consecutive: "
                    + (ids.size() == 3 && ids.get(1) == ids.get(0) + 1 && ids.get(2) == ids.get(1) + 1)
                    + (db == Databases.SQLSERVER ? " (row by row: the SQL Server driver has no keys after executeBatch)" : ""));
            out.println("books now: " + Books.count(conn));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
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
