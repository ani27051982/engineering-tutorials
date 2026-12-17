package com.tutorials.hibernate6.support;

import java.util.ArrayList;
import java.util.List;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Records every SQL string Hibernate is about to prepare.
 *
 * <p>A {@link StatementInspector} sees (and may rewrite) each statement; register one with
 * {@code hibernate.session_factory.statement_inspector}. Here it only remembers the SQL, so a
 * lesson can show what Hibernate generated, for example the {@code for update} of a pessimistic
 * lock. For everyday debugging {@code hibernate.show_sql=true} or the logger
 * {@code org.hibernate.SQL} does the same.
 *
 * @author Animesh Kumar Dubey
 */
public final class SqlLog implements StatementInspector {

    private static final long serialVersionUID = 1L;

    private final List<String> statements = new ArrayList<>();

    @Override
    public synchronized String inspect(String sql) {
        statements.add(sql);
        return sql; // returning it unchanged; an inspector may also rewrite it
    }

    /** @return the last statement recorded, or an empty string */
    public synchronized String last() {
        return statements.isEmpty() ? "" : statements.get(statements.size() - 1);
    }

    /** Forgets everything recorded so far. */
    public synchronized void clear() {
        statements.clear();
    }

    /**
     * The part of a SELECT from {@code from} onwards: the column list is long and says little.
     *
     * @param sql a statement
     * @return {@code "... from ..."}
     */
    public static String tail(String sql) {
        int from = sql.toLowerCase(java.util.Locale.ROOT).indexOf(" from ");
        return from < 0 ? sql : "..." + sql.substring(from);
    }
}
