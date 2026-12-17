package com.tutorials.jdbc.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
 * Shared plumbing for the lessons: creates the {@code books} table with its four seed rows, and
 * the plain row mapping that lesson 3 explains in detail. Every lesson calls {@link #reset} first,
 * so each demo starts from the same data and can run in any order, on any database.
 *
 * @author Animesh Kumar Dubey
 */
public final class Books {

    /** The column list used by every query, in table order. Never {@code SELECT *} in code:
     *  a new column would silently change what the mapping reads (and Oracle refuses updatable
     *  result sets over {@code SELECT *}). */
    public static final String COLUMNS = "id, title, author, isbn, price, published, stock";

    /** The rows {@link #reset} inserts, in id order 1 to 4. */
    public static final List<Book> SEED = List.of(
            Book.of("Effective Java", "Joshua Bloch", "978-0134685991", "45.00", LocalDate.of(2018, 1, 6), 10),
            Book.of("Java Concurrency in Practice", "Brian Goetz", "978-0321349606", "52.50", LocalDate.of(2006, 5, 9), 5),
            Book.of("Clean Code", "Robert C. Martin", "978-0132350884", "39.99", LocalDate.of(2008, 8, 1), 7),
            Book.of("Refactoring", "Martin Fowler", "978-0134757599", "47.25", LocalDate.of(2018, 11, 20), 0));

    /** ISBN of the first seed book, Effective Java (stock 10). */
    public static final String EFFECTIVE_JAVA = SEED.get(0).isbn();
    /** ISBN of the third seed book, Clean Code (stock 7). */
    public static final String CLEAN_CODE = SEED.get(2).isbn();
    /** ISBN of the fourth seed book, Refactoring (stock 0). */
    public static final String REFACTORING = SEED.get(3).isbn();

    private Books() {
    }

    /**
     * Drops and recreates {@code books} in {@code db}'s dialect and inserts {@link #SEED}.
     * Recreating (rather than deleting rows) also restarts the identity column at 1.
     *
     * @param conn an open connection to {@code db}, in auto-commit mode
     * @param db the database, for its DDL
     * @throws SQLException on any database error
     */
    public static void reset(Connection conn, Databases db) throws SQLException {
        try (Statement s = conn.createStatement()) {
            s.execute(db.dropTableSql("books"));
            s.execute(db.booksDdl());
        }
        for (Book book : SEED) {
            insert(conn, book);
        }
    }

    /**
     * Inserts one book (its id, if any, is ignored: the database generates it).
     *
     * @param conn an open connection
     * @param book the book
     * @throws SQLException for example a unique-key violation on the ISBN
     */
    public static void insert(Connection conn, Book book) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO books (title, author, isbn, price, published, stock) VALUES (?, ?, ?, ?, ?, ?)")) {
            bind(ps, book);
            ps.executeUpdate();
        }
    }

    /**
     * Binds the six non-id columns of {@code book} to parameters 1 to 6, in table order.
     * Nulls are bound with {@code setNull} and an explicit SQL type, which every driver accepts
     * (some reject {@code setObject(i, null)} because they cannot infer the type).
     *
     * @param ps a statement whose first six parameters are title, author, isbn, price, published, stock
     * @param book the values
     * @throws SQLException on a binding error
     */
    public static void bind(PreparedStatement ps, Book book) throws SQLException {
        ps.setString(1, book.title());
        if (book.author() == null) {
            ps.setNull(2, Types.VARCHAR);
        } else {
            ps.setString(2, book.author());
        }
        ps.setString(3, book.isbn());
        if (book.price() == null) {
            ps.setNull(4, Types.DECIMAL);
        } else {
            ps.setBigDecimal(4, book.price());
        }
        if (book.published() == null) {
            ps.setNull(5, Types.DATE);
        } else {
            ps.setObject(5, book.published()); // JDBC 4.2: LocalDate maps to DATE
        }
        ps.setInt(6, book.stock());
    }

    /**
     * Maps the current row of a result set over {@link #COLUMNS} to a {@link Book}.
     *
     * @param rs a result set positioned on a row
     * @return the book
     * @throws SQLException on a read error
     */
    public static Book map(ResultSet rs) throws SQLException {
        return new Book(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("author"),
                rs.getString("isbn"),
                money(rs.getBigDecimal("price")),
                rs.getObject("published", LocalDate.class),
                rs.getInt("stock"));
    }

    /**
     * Normalises a price to two decimals. Oracle's NUMBER(10,2) comes back as 1.5 rather than
     * 1.50 (same value, different scale), and {@link BigDecimal#equals} compares the scale too.
     *
     * @param value a price or {@code null}
     * @return the price with scale 2, or {@code null}
     */
    public static BigDecimal money(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * Every book, ordered by id.
     *
     * @param conn an open connection
     * @return the books
     * @throws SQLException on a database error
     */
    public static List<Book> findAll(Connection conn) throws SQLException {
        List<Book> books = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + COLUMNS + " FROM books ORDER BY id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                books.add(map(rs));
            }
        }
        return books;
    }

    /**
     * The stock of one book.
     *
     * @param conn an open connection
     * @param isbn the ISBN
     * @return the stock
     * @throws SQLException if the book does not exist or on a database error
     */
    public static int stock(Connection conn, String isbn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT stock FROM books WHERE isbn = ?")) {
            ps.setString(1, isbn);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("no book with ISBN " + isbn, "02000");
                }
                return rs.getInt(1);
            }
        }
    }

    /**
     * Number of rows in {@code books}.
     *
     * @param conn an open connection
     * @return the count
     * @throws SQLException on a database error
     */
    public static int count(Connection conn) throws SQLException {
        try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM books")) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
