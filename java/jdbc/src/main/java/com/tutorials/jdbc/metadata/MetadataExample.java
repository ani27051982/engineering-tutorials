package com.tutorials.jdbc.metadata;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import com.tutorials.jdbc.transactions.TransactionsExample;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lesson 8: metadata. JDBC can describe the database it is connected to
 * ({@link DatabaseMetaData}) and the shape of any query result ({@link ResultSetMetaData}).
 * Tools such as schema browsers, ORMs (Hibernate validates its mappings this way) and migration
 * libraries are built on these two interfaces.
 *
 * <p>Gotchas:
 * <ul>
 *   <li><b>Identifier case.</b> Unquoted names are stored upper case by H2 and Oracle
 *       ({@code BOOKS}), lower case by PostgreSQL ({@code books}), and as written by MySQL and SQL
 *       Server. {@code getTables} and {@code getColumns} match the stored case, so ask
 *       {@link DatabaseMetaData#storesUpperCaseIdentifiers()} first (see {@link #storedName}).</li>
 *   <li><b>Catalog versus schema.</b> MySQL calls its databases catalogs and has no schemas;
 *       Oracle has schemas (users) and no catalogs; PostgreSQL and SQL Server have both. Passing
 *       {@code conn.getCatalog()} and {@code conn.getSchema()} works everywhere.</li>
 *   <li>Metadata calls are slow on some databases (they run catalog queries): cache the answers.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class MetadataExample {

    private MetadataExample() {
    }

    /**
     * How {@code name}, written unquoted in DDL, is stored in this database's catalog.
     *
     * @param md the database metadata
     * @param name the unquoted identifier
     * @return the identifier in the stored case
     * @throws SQLException on a metadata error
     */
    public static String storedName(DatabaseMetaData md, String name) throws SQLException {
        if (md.storesUpperCaseIdentifiers()) {
            return name.toUpperCase(Locale.ROOT);
        }
        if (md.storesLowerCaseIdentifiers()) {
            return name.toLowerCase(Locale.ROOT);
        }
        return name;
    }

    /**
     * Facts about the database and the driver.
     *
     * @param conn an open connection
     * @return {@code "name: value"} lines
     * @throws SQLException on a metadata error
     */
    public static List<String> databaseFacts(Connection conn) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        List<String> lines = new ArrayList<>();
        lines.add("product: " + md.getDatabaseProductName() + " " + firstLine(md.getDatabaseProductVersion()));
        lines.add("driver: " + md.getDriverName() + " " + md.getDriverVersion());
        lines.add("JDBC version implemented by the driver: " + md.getJDBCMajorVersion() + "." + md.getJDBCMinorVersion());
        lines.add("identifier case: " + (md.storesUpperCaseIdentifiers() ? "UPPER" : md.storesLowerCaseIdentifiers() ? "lower" : "as written")
                + ", quote string: " + md.getIdentifierQuoteString());
        lines.add("transactions: " + md.supportsTransactions() + ", savepoints: " + md.supportsSavepoints()
                + ", default isolation: " + TransactionsExample.isolationName(md.getDefaultTransactionIsolation()));
        lines.add("batch updates: " + md.supportsBatchUpdates() + ", generated keys: " + md.supportsGetGeneratedKeys()
                + ", stored procedures: " + md.supportsStoredProcedures());
        return lines;
    }

    /**
     * Tables in the connection's current catalog and schema whose name matches {@code name}.
     *
     * @param conn an open connection
     * @param name the unquoted table name, any case
     * @return the table names as stored
     * @throws SQLException on a metadata error
     */
    public static List<String> findTables(Connection conn, String name) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        List<String> tables = new ArrayList<>();
        try (ResultSet rs = md.getTables(conn.getCatalog(), conn.getSchema(), storedName(md, name), new String[] {"TABLE"})) {
            while (rs.next()) {
                tables.add(rs.getString("TABLE_NAME"));
            }
        }
        return tables;
    }

    /**
     * The columns of a table, in table order.
     *
     * @param conn an open connection
     * @param table the unquoted table name, any case
     * @return {@code "name TYPE(size,digits) NULL|NOT NULL [auto]"} lines
     * @throws SQLException on a metadata error
     */
    public static List<String> describeColumns(Connection conn, String table) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        List<String> lines = new ArrayList<>();
        try (ResultSet rs = md.getColumns(conn.getCatalog(), conn.getSchema(), storedName(md, table), "%")) {
            while (rs.next()) {
                String type = rs.getString("TYPE_NAME");
                int size = rs.getInt("COLUMN_SIZE");
                int digits = rs.getInt("DECIMAL_DIGITS");
                String shape = type.matches("(?i).*char.*") ? "(" + size + ")"
                        : type.matches("(?i).*(decimal|numeric|number).*") ? "(" + size + "," + digits + ")"
                        : "";
                lines.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT) + " " + type + shape
                        + ("NO".equals(rs.getString("IS_NULLABLE")) ? " NOT NULL" : " NULL")
                        + ("YES".equals(rs.getString("IS_AUTOINCREMENT")) ? " auto-increment" : ""));
            }
        }
        return lines;
    }

    /**
     * The primary key of a table and, if it has one, its unique index on {@code isbn}.
     *
     * @param conn an open connection
     * @param table the unquoted table name
     * @return {@code "primary key: column"} lines, then {@code "unique: isbn"}
     * @throws SQLException on a metadata error
     */
    public static List<String> keys(Connection conn, String table) throws SQLException {
        DatabaseMetaData md = conn.getMetaData();
        String stored = storedName(md, table);
        List<String> keys = new ArrayList<>();
        try (ResultSet rs = md.getPrimaryKeys(conn.getCatalog(), conn.getSchema(), stored)) {
            while (rs.next()) {
                keys.add("primary key: " + rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
        }
        // unique=true, approximate=true (cheap; statistics may be stale but we only need names)
        try (ResultSet rs = md.getIndexInfo(conn.getCatalog(), conn.getSchema(), stored, true, true)) {
            while (rs.next()) {
                String column = rs.getString("COLUMN_NAME");
                if (column != null && column.equalsIgnoreCase("isbn")) {
                    keys.add("unique: isbn");
                }
            }
        }
        return keys;
    }

    /**
     * Describes the columns of a query's result. The query does run; only its rows are not read
     * here.
     *
     * @param conn an open connection
     * @param sql a query
     * @return {@code "label: SQL type -> Java class"} lines
     * @throws SQLException on a database error
     */
    public static List<String> describeQuery(Connection conn, String sql) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                lines.add(md.getColumnLabel(i).toLowerCase(Locale.ROOT) + ": " + md.getColumnTypeName(i)
                        + " -> " + md.getColumnClassName(i)
                        + (md.isNullable(i) == ResultSetMetaData.columnNoNulls ? ", not null" : ""));
            }
        }
        return lines;
    }

    private static String firstLine(String text) {
        return text.lines().findFirst().orElse("");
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
        out.println("== Lesson 8: metadata (" + db.key() + ") ==");
        try (Connection conn = db.connect()) {
            Books.reset(conn, db);
            out.println("DatabaseMetaData:");
            databaseFacts(conn).forEach(line -> out.println("  " + line));
            out.println("  tables named books: " + findTables(conn, "books"));
            out.println("  columns of books:");
            describeColumns(conn, "books").forEach(line -> out.println("    " + line));
            keys(conn, "books").forEach(line -> out.println("  " + line));
            out.println("ResultSetMetaData of SELECT id, title, price, published, stock * price AS stock_value:");
            describeQuery(conn, "SELECT id, title, price, published, stock * price AS stock_value FROM books")
                    .forEach(line -> out.println("  " + line));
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
