package com.tutorials.jdbc.resultsets;

import com.tutorials.jdbc.common.Book;
import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Lesson 3: reading a {@link ResultSet}.
 *
 * <ul>
 *   <li><b>Navigation.</b> A result set starts <i>before</i> the first row; {@code next()} moves
 *       to the next row and returns {@code false} after the last. The default type is
 *       {@code TYPE_FORWARD_ONLY}: one pass, front to back.</li>
 *   <li><b>Getters and NULL.</b> {@code getString}, {@code getBigDecimal} and {@code getObject}
 *       return {@code null} for SQL NULL, but the primitive getters cannot: {@code getInt} and
 *       {@code getDouble} return 0. Call {@code wasNull()} right after such a getter, or read a
 *       wrapper type with {@code getObject(col, Integer.class)}.</li>
 *   <li><b>Labels versus indexes.</b> {@code getString("title")} looks the column up by its label
 *       (the {@code AS} alias if there is one), is case-insensitive and survives reordering of the
 *       select list. {@code getString(2)} is 1-based and slightly faster, but breaks when the
 *       query changes. Prefer labels in application code.</li>
 *   <li><b>Mapping.</b> Turn each row into an object (here a {@link Book} record) immediately and
 *       close the result set; never pass a result set around. A small {@link RowMapper} is all a
 *       generic query helper needs (Spring's {@code JdbcTemplate} works exactly like this).</li>
 *   <li><b>Scrollable and updatable result sets.</b> Ask for them when creating the statement; the
 *       driver may silently give you less, so check {@code rs.getType()} and
 *       {@code rs.getConcurrency()}. See {@link #capabilities} for what each database offers.</li>
 *   <li><b>Fetch size.</b> How many rows the driver fetches per round trip. Defaults differ a lot:
 *       PostgreSQL and MySQL read the whole result into memory unless told otherwise, Oracle
 *       fetches 10 rows at a time, SQL Server streams with adaptive buffering. For big results set
 *       it explicitly. PostgreSQL only honours it with auto-commit off and a forward-only result
 *       set; MySQL needs {@code useCursorFetch=true} on the URL (or {@code Integer.MIN_VALUE} to
 *       stream row by row).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ResultSetExample {

    /**
     * Maps the current row of a result set to an object.
     *
     * @param <T> the row type
     */
    @FunctionalInterface
    public interface RowMapper<T> {
        /**
         * @param rs a result set positioned on a row (do not call {@code next()} here)
         * @return the mapped object
         * @throws SQLException on a read error
         */
        T map(ResultSet rs) throws SQLException;
    }

    private ResultSetExample() {
    }

    /**
     * Runs a parameterised query and maps every row: the core of every JDBC helper library.
     *
     * @param conn an open connection
     * @param sql the query, with {@code ?} placeholders
     * @param mapper maps one row
     * @param params values for the placeholders, in order (bound with {@code setObject})
     * @param <T> the row type
     * @return the mapped rows, in result order
     * @throws SQLException on a database error
     */
    public static <T> List<T> query(Connection conn, String sql, RowMapper<T> mapper, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            List<T> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapper.map(rs));
                }
            }
            return rows;
        }
    }

    /**
     * Maps a row by column label into a {@link Book}, reading the nullable price as a
     * {@code double} to show why {@code wasNull()} exists.
     *
     * @param rs a result set over {@link Books#COLUMNS}, positioned on a row
     * @return a line "title: price" where a NULL price is reported as such
     * @throws SQLException on a read error
     */
    public static String priceLine(ResultSet rs) throws SQLException {
        double price = rs.getDouble("price"); // 0.0 for NULL...
        boolean missing = rs.wasNull();       // ...so ask straight after the getter
        return rs.getString("title") + ": " + (missing ? "NULL (getDouble returned " + price + ")" : String.valueOf(price));
    }

    /**
     * Which result-set types and concurrencies this database's driver reports as supported.
     *
     * @param conn an open connection
     * @return one line per type, for example {@code "TYPE_SCROLL_INSENSITIVE: read-only yes, updatable yes"}
     * @throws SQLException on a metadata error
     */
    public static List<String> capabilities(Connection conn) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        List<String> lines = new ArrayList<>();
        int[] types = {ResultSet.TYPE_FORWARD_ONLY, ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.TYPE_SCROLL_SENSITIVE};
        for (int type : types) {
            lines.add(typeName(type) + ": read-only " + yes(md.supportsResultSetConcurrency(type, ResultSet.CONCUR_READ_ONLY))
                    + ", updatable " + yes(md.supportsResultSetConcurrency(type, ResultSet.CONCUR_UPDATABLE)));
        }
        return lines;
    }

    /**
     * The first scrollable type that this driver can also make updatable: scroll-insensitive on
     * H2, PostgreSQL, MySQL and Oracle; scroll-sensitive on SQL Server, whose driver refuses an
     * updatable scroll-insensitive cursor.
     *
     * @param conn an open connection
     * @return {@code ResultSet.TYPE_SCROLL_INSENSITIVE} or {@code TYPE_SCROLL_SENSITIVE}
     * @throws SQLException if neither is supported
     */
    public static int updatableScrollType(Connection conn) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        for (int type : new int[] {ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.TYPE_SCROLL_SENSITIVE}) {
            if (md.supportsResultSetConcurrency(type, ResultSet.CONCUR_UPDATABLE)) {
                return type;
            }
        }
        throw new SQLException("no updatable scrollable result sets", "0A000");
    }

    /**
     * Uses an updatable, scrollable result set to jump around and change one price in place
     * ({@code updateBigDecimal} + {@code updateRow} issue the UPDATE for you). Most code just
     * runs an UPDATE statement; this exists for row-by-row editing tools.
     *
     * @param conn an open connection
     * @param isbn the book to change
     * @param price the new price
     * @param log receives one line per navigation step
     * @throws SQLException on a database error
     */
    public static void scrollAndUpdate(Connection conn, String isbn, BigDecimal price, List<String> log) throws SQLException {
        int type = updatableScrollType(conn);
        // An explicit column list including the primary key: drivers need the key to update a
        // row, and Oracle downgrades SELECT * to read-only.
        try (Statement st = conn.createStatement(type, ResultSet.CONCUR_UPDATABLE);
             ResultSet rs = st.executeQuery("SELECT id, title, isbn, price FROM books ORDER BY id")) {
            log.add("asked for " + typeName(type) + "/CONCUR_UPDATABLE, got " + typeName(rs.getType())
                    + "/" + (rs.getConcurrency() == ResultSet.CONCUR_UPDATABLE ? "CONCUR_UPDATABLE" : "CONCUR_READ_ONLY"));
            rs.last();
            log.add("last() -> row " + rs.getRow() + ": " + rs.getString("title"));
            rs.absolute(2);
            log.add("absolute(2) -> " + rs.getString("title"));
            rs.previous();
            log.add("previous() -> " + rs.getString("title"));
            rs.beforeFirst();
            while (rs.next()) {
                if (rs.getString("isbn").equals(isbn)) {
                    rs.updateBigDecimal("price", price);
                    rs.updateRow();
                    log.add("updateRow() on " + rs.getString("title"));
                }
            }
        }
    }

    /**
     * Reads every book with an explicit fetch size inside a transaction (auto-commit off, which
     * PostgreSQL needs before it will fetch in chunks).
     *
     * @param conn an open connection
     * @param fetchSize rows per round trip
     * @return the number of rows read
     * @throws SQLException on a database error
     */
    public static int readWithFetchSize(Connection conn, int fetchSize) throws SQLException {
        boolean autoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + Books.COLUMNS + " FROM books ORDER BY id")) {
            ps.setFetchSize(fetchSize);
            int rows = 0;
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows++;
                }
            }
            conn.commit();
            return rows;
        } finally {
            conn.setAutoCommit(autoCommit);
        }
    }

    private static String typeName(int type) {
        return switch (type) {
            case ResultSet.TYPE_FORWARD_ONLY -> "TYPE_FORWARD_ONLY";
            case ResultSet.TYPE_SCROLL_INSENSITIVE -> "TYPE_SCROLL_INSENSITIVE";
            case ResultSet.TYPE_SCROLL_SENSITIVE -> "TYPE_SCROLL_SENSITIVE";
            default -> "type " + type;
        };
    }

    private static String yes(boolean value) {
        return value ? "yes" : "no";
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
        out.println("== Lesson 3: ResultSet (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
            Books.insert(conn, Book.of("Untitled Draft", null, "000-0000000001", null, null, 0));

            out.println("next() loop, getters by label and by index:");
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT title AS book_title, stock FROM books WHERE stock > ? ORDER BY id")) {
                ps.setInt(1, 5);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        // "book_title" is the label (the alias); index 2 is the stock column.
                        out.println("  " + rs.getString("book_title") + " / stock " + rs.getInt(2));
                    }
                }
            }

            out.println("NULL handling with wasNull():");
            for (String line : query(conn, "SELECT title, price FROM books WHERE isbn IN (?, ?) ORDER BY id",
                    ResultSetExample::priceLine, Books.CLEAN_CODE, "000-0000000001")) {
                out.println("  " + line);
            }

            out.println("mapped to records with a RowMapper:");
            List<Book> recent = query(conn, "SELECT " + Books.COLUMNS + " FROM books WHERE published >= ? ORDER BY published",
                    Books::map, java.time.LocalDate.of(2008, 1, 1));
            recent.forEach(b -> out.println("  " + b.summary()));

            out.println("scrollable / updatable support reported by the driver:");
            capabilities(conn).forEach(line -> out.println("  " + line));
            List<String> log = new ArrayList<>();
            scrollAndUpdate(conn, Books.CLEAN_CODE, new BigDecimal("29.99"), log);
            log.forEach(line -> out.println("  " + line));
            out.println("  price of Clean Code now " + query(conn, "SELECT price FROM books WHERE isbn = ?",
                    rs -> Books.money(rs.getBigDecimal(1)), Books.CLEAN_CODE).get(0));

            out.println("fetch size: read " + readWithFetchSize(conn, 2) + " rows, 2 per round trip");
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
