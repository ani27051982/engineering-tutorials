package com.tutorials.jdbc.callable;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;

/**
 * Lesson 7: calling stored procedures and functions with {@link CallableStatement}.
 *
 * <p>Two routines, created on each database by {@link #installRoutines}:
 * <ul>
 *   <li>procedure {@code raise_price(IN isbn, IN percent, OUT new_price)}: raises one book's price
 *       and hands back the new price in an OUT parameter;</li>
 *   <li>function {@code book_value(isbn)}: returns {@code price * stock}.</li>
 * </ul>
 *
 * <p>JDBC's escape syntax hides each database's own calling syntax ({@code CALL},
 * {@code EXEC}, {@code BEGIN ... END;}): the driver translates
 * <pre>{@code
 * {call raise_price(?, ?, ?)}     a procedure; OUT parameters are registered with registerOutParameter
 * {? = call book_value(?)}        a function; parameter 1 is the return value
 * }</pre>
 *
 * <p>The price formula is written {@code price * (100 + percent) / 100}, not
 * {@code price * (1 + percent / 100)}: when the database cannot tell a parameter's type it may
 * treat {@code ? / 100} as integer division and compute 0.
 *
 * <p>Gotchas per database:
 * <ul>
 *   <li><b>H2</b> has no stored-procedure language: a routine is a static Java method registered
 *       with {@code CREATE ALIAS name FOR 'package.Class.method'} (see {@link #raisePriceH2}). If
 *       the method's first parameter is a {@link Connection}, H2 passes the caller's connection.
 *       H2 has no OUT parameters, so its {@code raise_price} is a function that returns the new
 *       price and is called with {@code {? = call ...}}.</li>
 *   <li><b>PostgreSQL</b>: procedures (PostgreSQL 11+) need {@code escapeSyntaxCallMode=callIfNoReturn}
 *       on the URL (see {@link Databases#POSTGRESQL}); by default pgjdbc turns {@code {call}} into
 *       {@code SELECT * FROM ...}, which only works for functions. OUT parameters in procedures
 *       need PostgreSQL 14+.</li>
 *   <li><b>MySQL</b>: a function must declare {@code DETERMINISTIC}, {@code NO SQL} or
 *       {@code READS SQL DATA} when binary logging is on (the default).</li>
 *   <li><b>SQL Server</b>: OUT parameters are {@code OUTPUT}; {@code SET NOCOUNT ON} stops the
 *       procedure's own row counts from reaching the driver; scalar functions are called with the
 *       schema prefix ({@code dbo.book_value}).</li>
 *   <li>Register DECIMAL OUT parameters with a scale ({@code registerOutParameter(i, Types.DECIMAL, 2)}),
 *       otherwise SQL Server's driver returns 4 decimals.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CallableExample {

    private CallableExample() {
    }

    /**
     * The DDL that creates both routines on {@code db}, in order. Each string is one statement
     * (SQL Server and MySQL require a procedure body to be sent on its own).
     *
     * @param db the database
     * @return the statements
     */
    public static List<String> routineDdl(Databases db) {
        String self = CallableExample.class.getName();
        return switch (db) {
            case H2 -> List.of(
                    "DROP ALIAS IF EXISTS raise_price",
                    "DROP ALIAS IF EXISTS book_value",
                    "CREATE ALIAS raise_price FOR '" + self + ".raisePriceH2'",
                    "CREATE ALIAS book_value FOR '" + self + ".bookValueH2'");
            case POSTGRESQL -> List.of(
                    "DROP PROCEDURE IF EXISTS raise_price",
                    """
                    CREATE PROCEDURE raise_price(p_isbn VARCHAR, p_percent NUMERIC, OUT p_new_price NUMERIC)
                    LANGUAGE plpgsql AS $$
                    BEGIN
                      UPDATE books SET price = ROUND(price * (100 + p_percent) / 100, 2)
                       WHERE isbn = p_isbn
                      RETURNING price INTO p_new_price;
                    END $$""",
                    """
                    CREATE OR REPLACE FUNCTION book_value(p_isbn VARCHAR) RETURNS NUMERIC
                    LANGUAGE sql STABLE AS $$
                      SELECT price * stock FROM books WHERE isbn = p_isbn
                    $$""");
            case MYSQL -> List.of(
                    "DROP PROCEDURE IF EXISTS raise_price",
                    "DROP FUNCTION IF EXISTS book_value",
                    """
                    CREATE PROCEDURE raise_price(IN p_isbn VARCHAR(20), IN p_percent DECIMAL(5,2), OUT p_new_price DECIMAL(10,2))
                    BEGIN
                      UPDATE books SET price = ROUND(price * (100 + p_percent) / 100, 2) WHERE isbn = p_isbn;
                      SELECT price INTO p_new_price FROM books WHERE isbn = p_isbn;
                    END""",
                    """
                    CREATE FUNCTION book_value(p_isbn VARCHAR(20)) RETURNS DECIMAL(12,2)
                    READS SQL DATA
                    RETURN (SELECT price * stock FROM books WHERE isbn = p_isbn)""");
            case ORACLE -> List.of(
                    """
                    CREATE OR REPLACE PROCEDURE raise_price(p_isbn IN VARCHAR2, p_percent IN NUMBER, p_new_price OUT NUMBER) AS
                    BEGIN
                      UPDATE books SET price = ROUND(price * (100 + p_percent) / 100, 2)
                       WHERE isbn = p_isbn
                      RETURNING price INTO p_new_price;
                    END;""",
                    """
                    CREATE OR REPLACE FUNCTION book_value(p_isbn IN VARCHAR2) RETURN NUMBER AS
                      v_value NUMBER;
                    BEGIN
                      SELECT price * stock INTO v_value FROM books WHERE isbn = p_isbn;
                      RETURN v_value;
                    END;""");
            case SQLSERVER -> List.of(
                    """
                    CREATE OR ALTER PROCEDURE dbo.raise_price @isbn NVARCHAR(20), @percent DECIMAL(5,2), @new_price DECIMAL(10,2) OUTPUT
                    AS
                    BEGIN
                      SET NOCOUNT ON;
                      UPDATE books SET price = ROUND(price * (100 + @percent) / 100, 2) WHERE isbn = @isbn;
                      SELECT @new_price = price FROM books WHERE isbn = @isbn;
                    END""",
                    """
                    CREATE OR ALTER FUNCTION dbo.book_value(@isbn NVARCHAR(20)) RETURNS DECIMAL(12,2)
                    AS
                    BEGIN
                      RETURN (SELECT price * stock FROM books WHERE isbn = @isbn);
                    END""");
        };
    }

    /**
     * Creates (or replaces) both routines on {@code db}.
     *
     * @param conn an open connection to {@code db}
     * @param db the database
     * @throws SQLException on a DDL error
     */
    public static void installRoutines(Connection conn, Databases db) throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String ddl : routineDdl(db)) {
                st.execute(ddl);
            }
        }
    }

    /**
     * Calls {@code raise_price} and returns the new price from its OUT parameter (from the
     * function's return value on H2).
     *
     * @param conn an open connection
     * @param db the database, for the H2 and SQL Server differences
     * @param isbn the book
     * @param percent the raise in percent, for example 10
     * @return the new price, scale 2
     * @throws SQLException on a database error
     */
    public static BigDecimal raisePrice(Connection conn, Databases db, String isbn, BigDecimal percent) throws SQLException {
        if (db.isH2()) {
            try (CallableStatement cs = conn.prepareCall("{? = call raise_price(?, ?)}")) {
                cs.registerOutParameter(1, Types.DECIMAL, 2);
                cs.setString(2, isbn);
                cs.setBigDecimal(3, percent);
                cs.execute();
                return Books.money(cs.getBigDecimal(1));
            }
        }
        String name = db == Databases.SQLSERVER ? "dbo.raise_price" : "raise_price";
        try (CallableStatement cs = conn.prepareCall("{call " + name + "(?, ?, ?)}")) {
            cs.setString(1, isbn);
            cs.setBigDecimal(2, percent);
            cs.registerOutParameter(3, Types.DECIMAL, 2);
            cs.execute();
            return Books.money(cs.getBigDecimal(3));
        }
    }

    /**
     * Calls the function {@code book_value} with the {@code {? = call ...}} escape.
     *
     * @param conn an open connection
     * @param db the database (SQL Server needs the schema prefix)
     * @param isbn the book
     * @return {@code price * stock}, scale 2
     * @throws SQLException on a database error
     */
    public static BigDecimal bookValue(Connection conn, Databases db, String isbn) throws SQLException {
        String name = db == Databases.SQLSERVER ? "dbo.book_value" : "book_value";
        try (CallableStatement cs = conn.prepareCall("{? = call " + name + "(?)}")) {
            cs.registerOutParameter(1, Types.DECIMAL, 2);
            cs.setString(2, isbn);
            cs.execute();
            return Books.money(cs.getBigDecimal(1));
        }
    }

    /**
     * H2's {@code raise_price}: a static Java method registered with {@code CREATE ALIAS}. H2
     * passes the calling connection as the first argument, so the update joins the caller's
     * transaction.
     *
     * @param conn the caller's connection (supplied by H2)
     * @param isbn the book
     * @param percent the raise in percent
     * @return the new price
     * @throws SQLException on a database error
     */
    public static BigDecimal raisePriceH2(Connection conn, String isbn, BigDecimal percent) throws SQLException {
        try (PreparedStatement up = conn.prepareStatement(
                "UPDATE books SET price = ROUND(price * (100 + ?) / 100, 2) WHERE isbn = ?")) {
            up.setBigDecimal(1, percent);
            up.setString(2, isbn);
            up.executeUpdate();
        }
        try (PreparedStatement q = conn.prepareStatement("SELECT price FROM books WHERE isbn = ?")) {
            q.setString(1, isbn);
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1) : null;
            }
        }
    }

    /**
     * H2's {@code book_value} function, also a Java method.
     *
     * @param conn the caller's connection (supplied by H2)
     * @param isbn the book
     * @return {@code price * stock}, or {@code null} for an unknown ISBN
     * @throws SQLException on a database error
     */
    public static BigDecimal bookValueH2(Connection conn, String isbn) throws SQLException {
        try (PreparedStatement q = conn.prepareStatement("SELECT price, stock FROM books WHERE isbn = ?")) {
            q.setString(1, isbn);
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() ? rs.getBigDecimal(1).multiply(BigDecimal.valueOf(rs.getInt(2))).setScale(2, RoundingMode.HALF_UP) : null;
            }
        }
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
        out.println("== Lesson 7: CallableStatement (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
            installRoutines(conn, db);
            out.println("routines created with:");
            for (String ddl : routineDdl(db)) {
                out.println("  " + ddl.lines().findFirst().orElse("").trim());
            }
            out.println("book_value(Effective Java) before: " + bookValue(conn, db, Books.EFFECTIVE_JAVA));
            String call = db.isH2() ? "{? = call raise_price(?, ?)}  (H2: no OUT parameters)" : "{call raise_price(?, ?, ?)}  (third is OUT)";
            out.println(call + " +10% -> new price " + raisePrice(conn, db, Books.EFFECTIVE_JAVA, BigDecimal.TEN));
            out.println("{? = call book_value(?)} after -> " + bookValue(conn, db, Books.EFFECTIVE_JAVA));

            try (CallableStatement cs = conn.prepareCall("{call no_such_procedure(?)}")) {
                cs.setInt(1, 1);
                cs.execute();
            } catch (SQLException e) {
                out.println("unknown procedure -> SQLException, SQLState " + e.getSQLState());
            }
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
