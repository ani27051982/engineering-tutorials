package com.tutorials.jdbc.connections;

import com.tutorials.jdbc.common.Books;
import com.tutorials.jdbc.common.Databases;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Lesson 1: getting a connection. {@link DriverManager} versus {@link DataSource}, what a JDBC URL
 * looks like on each database, how drivers are found, and closing everything with
 * try-with-resources.
 *
 * <p><b>Driver loading.</b> Since JDBC 4.0 (Java 6) every driver jar lists its
 * {@link Driver} class in {@code META-INF/services/java.sql.Driver}. {@link DriverManager} loads
 * them all through the {@link java.util.ServiceLoader} the first time it is used, so the old
 * {@code Class.forName("org.postgresql.Driver")} line does nothing useful any more. (It is still
 * needed in one case: a driver jar that is not on the class path DriverManager sees, such as a
 * plug-in class loader.)
 *
 * <p><b>DriverManager or DataSource?</b> {@code DriverManager.getConnection(url, user, password)}
 * opens a brand-new physical connection every time and needs the URL and password at the call
 * site. A {@link DataSource} is an object you configure once (URL, credentials, pool size) and
 * hand to the code that needs connections, which then only calls {@code getConnection()}. That
 * is why applications use a DataSource: configuration lives in one place, tests can pass an H2
 * one, and swapping in a connection pool (lesson 9) changes no calling code. Spring's
 * {@code JdbcTemplate} and Hibernate both take a DataSource.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConnectionsExample {

    /**
     * The shape of a JDBC URL for every database in this tutorial (values in angle brackets are
     * placeholders). The prefix after {@code jdbc:} picks the driver; the rest is the driver's own
     * syntax, which is why they all look different.
     */
    public static final Map<String, String> URL_FORMS = urlForms();

    private ConnectionsExample() {
    }

    private static Map<String, String> urlForms() {
        Map<String, String> forms = new LinkedHashMap<>();
        forms.put("h2", "jdbc:h2:mem:<name>   (or jdbc:h2:file:<path>, jdbc:h2:tcp://<host>/<path>)");
        forms.put("postgresql", "jdbc:postgresql://<host>:5432/<database>?currentSchema=<schema>");
        forms.put("mysql", "jdbc:mysql://<host>:3306/<database>?<property>=<value>");
        forms.put("oracle", "jdbc:oracle:thin:@//<host>:1521/<service>");
        forms.put("sqlserver", "jdbc:sqlserver://<host>:1433;databaseName=<db>;encrypt=true");
        return forms;
    }

    /**
     * The class names of every driver DriverManager has registered, sorted. With this module's
     * class path that is all five, found through the ServiceLoader without any
     * {@code Class.forName}.
     *
     * @return the driver class names
     */
    public static List<String> registeredDrivers() {
        return DriverManager.drivers().map(d -> d.getClass().getName()).sorted().toList();
    }

    /**
     * Which registered driver would handle {@code url}: {@link DriverManager#getDriver} asks each
     * driver {@link Driver#acceptsURL} and takes the first that says yes. ({@code getConnection}
     * instead calls {@link Driver#connect} on each; a driver answers {@code null} for a foreign URL.)
     *
     * @param url a JDBC URL
     * @return the driver's class name
     * @throws SQLException with SQLState 08001 ("No suitable driver") if none accepts it
     */
    public static String driverFor(String url) throws SQLException {
        return DriverManager.getDriver(url).getClass().getName();
    }

    /**
     * Counts the books with the old-style API: URL and credentials at the call site.
     *
     * @param db the database
     * @return the number of books
     * @throws SQLException on a connection or query error
     */
    public static int countWithDriverManager(Databases db) throws SQLException {
        db.ensureNamespace();
        try (Connection conn = DriverManager.getConnection(db.url(), db.user(), db.password());
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM books")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /**
     * Counts the books through a {@link DataSource}: this code does not know the URL, the
     * password or whether connections are pooled.
     *
     * @param dataSource where connections come from
     * @return the number of books
     * @throws SQLException on a connection or query error
     */
    public static int countWithDataSource(DataSource dataSource) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM books")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /**
     * Wraps a connection so that closing it, or a prepared statement or result set created from it,
     * appends a line to {@code log}. Used to show the order in which try-with-resources closes.
     *
     * @param conn the real connection
     * @param log receives "closed Connection", "closed PreparedStatement", "closed ResultSet"
     * @return the traced connection
     */
    public static Connection traced(Connection conn, List<String> log) {
        return trace(conn, Connection.class, log);
    }

    @SuppressWarnings("unchecked")
    private static <T> T trace(T target, Class<T> type, List<String> log) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            if (method.getName().equals("close")) {
                log.add("closed " + type.getSimpleName());
            }
            // Statements and result sets made by a traced object are traced too.
            if (result instanceof ResultSet rs && method.getReturnType() == ResultSet.class) {
                return trace(rs, ResultSet.class, log);
            }
            if (result instanceof PreparedStatement ps && method.getReturnType() == PreparedStatement.class) {
                return trace(ps, PreparedStatement.class, log);
            }
            return result;
        });
    }

    /**
     * Runs the walkthrough on the database chosen by {@link Databases#current()}.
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
        out.println("== Lesson 1: DriverManager vs DataSource (" + db.key() + ") ==");
        out.println("drivers registered through META-INF/services/java.sql.Driver (no Class.forName):");
        registeredDrivers().forEach(d -> out.println("  " + d));

        out.println("JDBC URL forms (the prefix picks the driver):");
        URL_FORMS.forEach((key, form) -> out.printf("  %-11s %s%n", key, form));
        try {
            for (Databases each : Databases.values()) {
                out.printf("  %-11s handled by %s%n", each.key(), driverFor(each.url()));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }

        try {
            // Each lesson starts from the same four rows.
            try (Connection conn = db.connect()) {
                Books.reset(conn, db);
            }
            out.println("DriverManager.getConnection(url, user, password): " + countWithDriverManager(db) + " books");
            DataSource ds = db.dataSource();
            out.println("DataSource " + ds.getClass().getName() + ": " + countWithDataSource(ds) + " books");

            // try-with-resources closes in the reverse order of opening: result set, statement,
            // connection, even when the body throws. Closing a connection also closes its
            // statements, but until then a forgotten one keeps its cursor open, so close each one.
            List<String> log = new ArrayList<>();
            try (Connection conn = traced(db.connect(), log);
                 PreparedStatement ps = conn.prepareStatement("SELECT title FROM books WHERE stock > ? ORDER BY id");
                 ResultSet rs = bindAndRun(ps, 5)) {
                while (rs.next()) {
                    out.println("  in stock > 5: " + rs.getString(1));
                }
                out.println("  connection valid: " + conn.isValid(2));
            }
            out.println("closing order: " + String.join(", ", log));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }

        // Error path: a URL no driver accepts.
        try {
            DriverManager.getConnection("jdbc:nosuchdb://localhost/books");
        } catch (SQLException e) {
            out.println("unknown URL -> SQLState " + e.getSQLState() + ": " + e.getMessage());
        }
    }

    private static ResultSet bindAndRun(PreparedStatement ps, int minStock) throws SQLException {
        ps.setInt(1, minStock);
        return ps.executeQuery();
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
