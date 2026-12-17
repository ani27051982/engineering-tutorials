package com.tutorials.jdbc.statements;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Lesson 2: {@link Statement} versus {@link PreparedStatement}.
 *
 * <p>A {@code Statement} sends a finished SQL string. If any part of that string comes from a
 * user, the user can change the SQL itself: that is SQL injection, still one of the most common
 * security bugs. A {@code PreparedStatement} sends the SQL with {@code ?} placeholders and the
 * values separately, so a value can never become SQL, whatever characters it contains. It also
 * lets the database (or driver) parse and plan the statement once and run it many times.
 *
 * <p>Rules of thumb:
 * <ul>
 *   <li>Use {@code PreparedStatement} for every statement that has a value in it. Plain
 *       {@code Statement} is for fixed DDL such as {@code CREATE TABLE}.</li>
 *   <li>Placeholders stand for values only, never for table or column names: {@code ORDER BY ?}
 *       sorts by a constant. Pick identifiers from a fixed list in code instead.</li>
 *   <li>Bind with the setter for the column's type ({@code setBigDecimal} for DECIMAL,
 *       {@code setObject(i, LocalDate)} for DATE) and use {@code setNull(i, Types.X)} for NULL.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class StatementsExample {

    /** A "title" that closes the string literal and adds a condition that is always true. */
    public static final String INJECTION = "x' OR '1'='1";

    private StatementsExample() {
    }

    /**
     * The SQL that string concatenation builds for {@code title} (shown by the demo).
     *
     * @param title the user's input
     * @return the SQL text
     */
    public static String unsafeSql(String title) {
        return "SELECT title FROM books WHERE title = '" + title + "' ORDER BY id";
    }

    /**
     * VULNERABLE on purpose: finds books by title by concatenating the input into the SQL.
     * With {@link #INJECTION} as the title it returns every row.
     *
     * @param conn an open connection
     * @param title the user's input
     * @return the matching titles
     * @throws SQLException on a database error (or a syntax error injected by the input)
     */
    public static List<String> findByTitleUnsafe(Connection conn, String title) throws SQLException {
        List<String> titles = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(unsafeSql(title))) {
            while (rs.next()) {
                titles.add(rs.getString(1));
            }
        }
        return titles;
    }

    /**
     * Safe version: the title is bound as a parameter, so it is compared as a value.
     *
     * @param conn an open connection
     * @param title the user's input
     * @return the matching titles
     * @throws SQLException on a database error
     */
    public static List<String> findByTitle(Connection conn, String title) throws SQLException {
        List<String> titles = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT title FROM books WHERE title = ? ORDER BY id")) {
            ps.setString(1, title);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    titles.add(rs.getString(1));
                }
            }
        }
        return titles;
    }

    /**
     * Books published in a date range, bound with {@code setObject(i, LocalDate)}. JDBC 4.2
     * drivers map {@link LocalDate} to DATE, {@code LocalDateTime} to TIMESTAMP and
     * {@code OffsetDateTime} to TIMESTAMP WITH TIME ZONE, with no time-zone conversion for the
     * first two (unlike the old {@code java.sql.Date}, which goes through the JVM's zone).
     *
     * @param conn an open connection
     * @param from first day, inclusive
     * @param to last day, inclusive
     * @return the matching titles, oldest first
     * @throws SQLException on a database error
     */
    public static List<String> publishedBetween(Connection conn, LocalDate from, LocalDate to) throws SQLException {
        List<String> titles = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT title FROM books WHERE published BETWEEN ? AND ? ORDER BY published")) {
            ps.setObject(1, from);
            ps.setObject(2, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    titles.add(rs.getString(1));
                }
            }
        }
        return titles;
    }

    /**
     * Sets the price of every book cheaper than {@code below}, re-executing one prepared
     * statement with different parameters (the point of preparing it).
     *
     * @param conn an open connection
     * @param isbns the books to update
     * @param price the new price, or {@code null} to clear it
     * @return the number of rows updated
     * @throws SQLException on a database error
     */
    public static int setPrice(Connection conn, List<String> isbns, BigDecimal price) throws SQLException {
        int updated = 0;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE books SET price = ? WHERE isbn = ?")) {
            for (String isbn : isbns) {
                if (price == null) {
                    ps.setNull(1, Types.DECIMAL);
                } else {
                    ps.setBigDecimal(1, price);
                }
                ps.setString(2, isbn);
                updated += ps.executeUpdate(); // the row count, 0 if no book has that ISBN
            }
        }
        return updated;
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
        out.println("== Lesson 2: Statement vs PreparedStatement (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);

            out.println("normal input 'Clean Code':");
            out.println("  Statement         -> " + findByTitleUnsafe(conn, "Clean Code"));
            out.println("  PreparedStatement -> " + findByTitle(conn, "Clean Code"));

            out.println("crafted input " + INJECTION + ":");
            out.println("  SQL built by concatenation: " + unsafeSql(INJECTION));
            out.println("  Statement         -> " + findByTitleUnsafe(conn, INJECTION).size() + " rows (every book leaked)");
            out.println("  PreparedStatement -> " + findByTitle(conn, INJECTION).size() + " rows (compared as a value)");

            // An apostrophe in real data breaks the concatenated SQL but not the prepared one.
            Books.insert(conn, Book.of("Head First Design Patterns", null, "978-0596007126", null, null, 3));
            Books.insert(conn, Book.of("Don't Make Me Think", "Steve Krug", "978-0321965516", "32.00", LocalDate.of(2014, 1, 1), 2));
            out.println("title with an apostrophe:");
            try {
                findByTitleUnsafe(conn, "Don't Make Me Think");
            } catch (SQLException e) {
                out.println("  Statement         -> SQL error, SQLState " + e.getSQLState() + " (the apostrophe ended the string literal)");
            }
            out.println("  PreparedStatement -> " + findByTitle(conn, "Don't Make Me Think"));

            out.println("setNull / setObject(LocalDate):");
            Book inserted = Books.findAll(conn).stream()
                    .filter(b -> b.isbn().equals("978-0596007126")).findFirst().orElseThrow();
            out.println("  inserted with setNull for author, price, published -> " + inserted.summary());
            out.println("  published 2006-01-01..2010-12-31 -> "
                    + publishedBetween(conn, LocalDate.of(2006, 1, 1), LocalDate.of(2010, 12, 31)));
            out.println("  one prepared UPDATE run twice -> "
                    + setPrice(conn, List.of(Books.CLEAN_CODE, "978-0596007126"), new BigDecimal("35.00")) + " rows");
            out.println("  unknown ISBN -> " + setPrice(conn, List.of("000-0000000000"), BigDecimal.ONE) + " rows (no error, just 0)");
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
