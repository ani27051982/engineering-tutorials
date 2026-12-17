package com.tutorials.hibernate5.support;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.hibernate.Session;

/**
 * Reads what Hibernate created from the database itself, through plain JDBC
 * ({@link DatabaseMetaData}), so the lessons can show the real tables and column types.
 *
 * <p>{@code session.doReturningWork} hands the session's own JDBC connection to a callback: the
 * standard escape hatch when you need JDBC inside a Hibernate transaction. Names are printed in
 * lower case because databases disagree on case (H2 and Oracle upper-case unquoted names).
 *
 * @author Animesh Kumar Dubey
 */
public final class Schema {

    private Schema() {
    }

    /**
     * Lists the tables in the connection's own catalog/schema.
     *
     * @param session an open session
     * @return lower-case table names, sorted
     */
    public static List<String> tables(Session session) {
        return session.doReturningWork(connection -> {
            TreeSet<String> names = new TreeSet<>();
            try (ResultSet rs = connection.getMetaData().getTables(connection.getCatalog(), schema(connection),
                    "%", new String[] {"TABLE"})) {
                while (rs.next()) {
                    names.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
                }
            }
            return new ArrayList<>(names);
        });
    }

    /**
     * Lists the columns of one table as {@code name type}, in column order.
     *
     * @param session an open session
     * @param table table name in any case
     * @return lines such as {@code price numeric(8,2)}
     */
    public static List<String> columns(Session session, String table) {
        return session.doReturningWork(connection -> {
            List<String> columns = new ArrayList<>();
            DatabaseMetaData meta = connection.getMetaData();
            for (String candidate : new String[] {table, table.toUpperCase(Locale.ROOT)}) {
                try (ResultSet rs = meta.getColumns(connection.getCatalog(), schema(connection), candidate, "%")) {
                    while (rs.next()) {
                        // lower-case the type keyword only: enum('FICTION', ...) keeps its values
                        String type = lowerKeyword(rs.getString("TYPE_NAME"));
                        if (type.contains("char") || type.equals("numeric") || type.equals("decimal")
                                || type.equals("number")) {
                            int size = rs.getInt("COLUMN_SIZE");
                            int scale = rs.getInt("DECIMAL_DIGITS");
                            type += type.contains("char") ? "(" + size + ")" : "(" + size + "," + scale + ")";
                        }
                        columns.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT) + " " + type);
                    }
                }
                if (!columns.isEmpty()) {
                    break;
                }
            }
            return columns;
        });
    }

    private static String lowerKeyword(String type) {
        int paren = type.indexOf('(');
        return paren < 0 ? type.toLowerCase(Locale.ROOT)
                : type.substring(0, paren).toLowerCase(Locale.ROOT) + type.substring(paren);
    }

    private static String schema(Connection connection) throws SQLException {
        // MySQL has catalogs (databases) but no schemas, and returns null here.
        return connection.getSchema();
    }
}
