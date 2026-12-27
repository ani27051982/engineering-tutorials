package com.tutorials.jdbc.transactions;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Lesson 4: transactions.
 *
 * <p>A new JDBC connection is in <b>auto-commit</b> mode: every statement is its own transaction
 * and is committed as soon as it finishes. That is fine for a single statement, and wrong as soon
 * as two statements must succeed or fail together (take stock from one book, add it to another).
 * The pattern is always the same:
 *
 * <pre>{@code
 * conn.setAutoCommit(false);
 * try {
 *     ... several statements ...
 *     conn.commit();
 * } catch (Throwable e) {          // an Error too, see below
 *     conn.rollback();
 *     throw e;
 * } finally {
 *     conn.setAutoCommit(true);   // a pooled connection goes back to the pool in this state
 * }
 * }</pre>
 *
 * <p>{@code setAutoCommit(true)} commits the open transaction, so every failure must roll back
 * before it. With {@code catch (SQLException e)} alone, a {@code NullPointerException} between the
 * two statements would commit the first one.
 *
 * <p><b>Savepoints</b> mark a point inside a transaction you can roll back to without losing the
 * work before it. <b>Isolation levels</b> decide what a transaction sees of other transactions'
 * uncommitted and newly committed changes; see {@link #isolationReport}.
 *
 * <p>DDL gotcha: on MySQL, Oracle and H2, {@code CREATE}/{@code DROP}/{@code ALTER} commit the
 * current transaction implicitly; on PostgreSQL and SQL Server DDL is transactional and can be
 * rolled back.
 *
 * @author Animesh Kumar Dubey
 */
public final class TransactionsExample {

    /**
     * Work to run inside a transaction.
     */
    @FunctionalInterface
    public interface TransactionalWork {
        /**
         * @param conn the connection, with auto-commit off
         * @throws SQLException to make the transaction roll back
         */
        void run(Connection conn) throws SQLException;
    }

    private TransactionsExample() {
    }

    /**
     * Runs {@code work} as one transaction: commit if it returns, roll back if it throws anything,
     * and restore the connection's auto-commit mode. If the rollback itself fails, auto-commit
     * stays off: switching it on would commit the half-done work.
     *
     * @param conn an open connection
     * @param work the statements to run
     * @throws SQLException whatever {@code work} threw, after the rollback
     */
    public static void inTransaction(Connection conn, TransactionalWork work) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            work.run(conn);
            conn.commit();
        } catch (Throwable e) {
            try {
                conn.rollback();
                conn.setAutoCommit(autoCommit);
            } catch (SQLException cleanupFailure) {
                e.addSuppressed(cleanupFailure); // keep the original error as the main one
            }
            throw e;
        }
        conn.setAutoCommit(autoCommit);
    }

    /**
     * Moves {@code quantity} copies of stock from one book to another, atomically.
     *
     * <p>The taking UPDATE only succeeds when there is enough stock ({@code AND stock >= ?}), so
     * the check and the change are one statement and no other transaction can slip in between.
     *
     * <p><b>Deadlocks.</b> Each UPDATE locks its row until commit. If one transaction moves stock
     * A to B (locks A, then wants B) while another moves B to A (locks B, then wants A), each waits
     * for the other forever; the database detects the cycle and aborts one of them (lesson 10).
     * The cure is to lock rows in the same order everywhere: here the two UPDATEs run in ISBN
     * order, whichever way the stock moves. If the "take" turns out to fail, the transaction rolls
     * back the "give" that ran first.
     *
     * @param conn an open connection (left in its original auto-commit mode)
     * @param fromIsbn the book that gives stock
     * @param toIsbn the book that receives it
     * @param quantity copies to move, positive
     * @throws IllegalArgumentException if {@code quantity} is not positive (a negative one would move
     *     stock backwards, past the stock check)
     * @throws SQLException with SQLState 22003 if the source has too little stock, 02000 if the
     *     target does not exist (both after rolling back), or any database error
     */
    public static void moveStock(Connection conn, String fromIsbn, String toIsbn, int quantity) throws SQLException {
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive, was " + quantity);
        }
        inTransaction(conn, c -> {
            try (PreparedStatement take = c.prepareStatement(
                    "UPDATE books SET stock = stock - ? WHERE isbn = ? AND stock >= ?");
                 PreparedStatement give = c.prepareStatement("UPDATE books SET stock = stock + ? WHERE isbn = ?")) {
                take.setInt(1, quantity);
                take.setString(2, fromIsbn);
                take.setInt(3, quantity);
                give.setInt(1, quantity);
                give.setString(2, toIsbn);
                boolean takeFirst = fromIsbn.compareTo(toIsbn) < 0;
                int taken = takeFirst ? take.executeUpdate() : -1;
                int given = give.executeUpdate();
                if (!takeFirst) {
                    taken = take.executeUpdate();
                }
                if (taken != 1) {
                    throw new SQLException("not enough stock in " + fromIsbn, "22003");
                }
                if (given != 1) {
                    throw new SQLException("no book with ISBN " + toIsbn, "02000");
                }
            }
        });
    }

    /**
     * The WRONG way, for comparison: the same two updates in auto-commit mode. If the second one
     * finds no row, the first one is already committed and the copies are gone.
     *
     * @param conn an open connection in auto-commit mode
     * @param fromIsbn the book that gives stock
     * @param toIsbn the book that receives it
     * @param quantity copies to move
     * @return {@code true} if both rows were updated
     * @throws SQLException on a database error
     */
    public static boolean moveStockWithoutTransaction(Connection conn, String fromIsbn, String toIsbn, int quantity)
            throws SQLException {
        try (PreparedStatement take = conn.prepareStatement("UPDATE books SET stock = stock - ? WHERE isbn = ? AND stock >= ?");
             PreparedStatement give = conn.prepareStatement("UPDATE books SET stock = stock + ? WHERE isbn = ?")) {
            take.setInt(1, quantity);
            take.setString(2, fromIsbn);
            take.setInt(3, quantity);
            if (take.executeUpdate() != 1) {
                return false;
            }
            give.setInt(1, quantity);
            give.setString(2, toIsbn);
            return give.executeUpdate() == 1;
        }
    }

    /**
     * Inserts two books in one transaction, rolls back to a savepoint taken between them, and
     * commits: only the first book remains.
     *
     * @param conn an open connection
     * @param kept the book inserted before the savepoint
     * @param discarded the book inserted after it
     * @throws SQLException on a database error
     */
    public static void insertWithSavepoint(Connection conn, Book kept, Book discarded) throws SQLException {
        inTransaction(conn, c -> {
            Books.insert(c, kept);
            Savepoint afterFirst = c.setSavepoint("after_first");
            Books.insert(c, discarded);
            c.rollback(afterFirst); // undoes only the second insert
            // Some drivers keep savepoint resources until released (Oracle does not support it).
        });
    }

    /**
     * The connection's current isolation level and which of the four standard levels the
     * database supports.
     *
     * @param conn an open connection
     * @return lines for the demo
     * @throws SQLException on a metadata error
     */
    public static List<String> isolationReport(Connection conn) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        List<String> lines = new ArrayList<>();
        lines.add("default isolation: " + isolationName(conn.getTransactionIsolation()));
        int[] levels = {Connection.TRANSACTION_READ_UNCOMMITTED, Connection.TRANSACTION_READ_COMMITTED,
            Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_SERIALIZABLE};
        List<String> supported = new ArrayList<>();
        for (int level : levels) {
            if (md.supportsTransactionIsolationLevel(level)) {
                supported.add(isolationName(level));
            }
        }
        lines.add("supported: " + String.join(", ", supported));
        return lines;
    }

    /**
     * @param level a {@code Connection.TRANSACTION_*} constant
     * @return its name, for example {@code READ_COMMITTED}
     */
    public static String isolationName(int level) {
        return switch (level) {
            case Connection.TRANSACTION_NONE -> "NONE";
            case Connection.TRANSACTION_READ_UNCOMMITTED -> "READ_UNCOMMITTED";
            case Connection.TRANSACTION_READ_COMMITTED -> "READ_COMMITTED";
            case Connection.TRANSACTION_REPEATABLE_READ -> "REPEATABLE_READ";
            case Connection.TRANSACTION_SERIALIZABLE -> "SERIALIZABLE";
            default -> "level " + level;
        };
    }

    private static String stocks(Connection conn) throws SQLException {
        return "Effective Java " + Books.stock(conn, Books.EFFECTIVE_JAVA) + ", Refactoring " + Books.stock(conn, Books.REFACTORING);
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
        out.println("== Lesson 4: transactions (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
            out.println("auto-commit on a new connection: " + conn.getAutoCommit());
            out.println("stock before: " + stocks(conn));

            moveStock(conn, Books.EFFECTIVE_JAVA, Books.REFACTORING, 3);
            out.println("moved 3 in one transaction -> " + stocks(conn));

            try {
                moveStock(conn, Books.EFFECTIVE_JAVA, Books.REFACTORING, 100);
            } catch (SQLException e) {
                out.println("move 100 -> rolled back (" + e.getSQLState() + " " + e.getMessage() + ") -> " + stocks(conn));
            }
            try {
                moveStock(conn, Books.EFFECTIVE_JAVA, "000-0000000000", 2);
            } catch (SQLException e) {
                out.println("move 2 to a missing book in a transaction -> rolled back -> " + stocks(conn));
            }
            boolean both = moveStockWithoutTransaction(conn, Books.EFFECTIVE_JAVA, "000-0000000000", 2);
            out.println("same move with auto-commit -> both updated: " + both + ", " + stocks(conn) + " (2 copies lost)");
            out.println("auto-commit restored after each transaction: " + conn.getAutoCommit());

            insertWithSavepoint(conn,
                    Book.of("Domain-Driven Design", "Eric Evans", "978-0321125217", "60.00", LocalDate.of(2003, 8, 20), 4),
                    Book.of("Discarded Draft", null, "000-0000000002", null, null, 0));
            out.println("savepoint: inserted 2, rolled back to the savepoint, committed -> "
                    + Books.count(conn) + " books, last: " + Books.findAll(conn).get(Books.count(conn) - 1).title());

            isolationReport(conn).forEach(line -> out.println(line));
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
