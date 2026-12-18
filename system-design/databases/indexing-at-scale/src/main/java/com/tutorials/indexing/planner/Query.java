package com.tutorials.indexing.planner;

import com.tutorials.indexing.table.Row;
import com.tutorials.indexing.table.Schema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A query on {@code orders}: equality predicates, at most one range predicate, and the columns
 * to return. {@code SELECT id, amount FROM orders WHERE userId = 42 AND createdAt BETWEEN a AND b}
 * is {@code Query.where("userId", 42).between("createdAt", a, b).select("id", "amount")}.
 *
 * @param eq          column = value predicates, in the order given
 * @param rangeColumn column of the range predicate, or null
 * @param rangeFrom   lower bound (inclusive)
 * @param rangeTo     upper bound (inclusive)
 * @param select      columns to return; empty means all
 * @author Animesh Kumar Dubey
 */
public record Query(Map<String, Long> eq, String rangeColumn, long rangeFrom, long rangeTo, List<String> select) {

    /** Validates column names. */
    public Query {
        eq = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(eq));
        select = List.copyOf(select);
        for (String c : eq.keySet()) {
            check(c);
        }
        if (rangeColumn != null) {
            check(rangeColumn);
            if (eq.containsKey(rangeColumn)) {
                throw new IllegalArgumentException(rangeColumn + " has both an equality and a range");
            }
        }
        for (String c : select) {
            check(c);
        }
    }

    private static void check(String c) {
        if (!Schema.isColumn(c)) {
            throw new IllegalArgumentException("unknown column " + c + "; columns are id and " + Schema.COLUMNS);
        }
    }

    /** @return a query with no predicates (all rows, all columns) */
    public static Query all() {
        return new Query(Map.of(), null, 0, 0, List.of());
    }

    /**
     * A query with one equality predicate.
     *
     * @param column the column
     * @param value  the value
     * @return the query
     */
    public static Query where(String column, long value) {
        return all().and(column, value);
    }

    /**
     * Adds an equality predicate.
     *
     * @param column the column
     * @param value  the value
     * @return the new query
     */
    public Query and(String column, long value) {
        Map<String, Long> m = new LinkedHashMap<>(eq);
        m.put(column, value);
        return new Query(m, rangeColumn, rangeFrom, rangeTo, select);
    }

    /**
     * Sets the range predicate.
     *
     * @param column the column
     * @param from   lower bound, inclusive
     * @param to     upper bound, inclusive
     * @return the new query
     */
    public Query between(String column, long from, long to) {
        return new Query(eq, column, from, to, select);
    }

    /**
     * Sets the returned columns.
     *
     * @param columns column names
     * @return the new query
     */
    public Query select(String... columns) {
        return new Query(eq, rangeColumn, rangeFrom, rangeTo, List.of(columns));
    }

    /** @return the predicate columns, equality first */
    public List<String> predicateColumns() {
        List<String> out = new ArrayList<>(eq.keySet());
        if (rangeColumn != null) {
            out.add(rangeColumn);
        }
        return out;
    }

    /** @return every column the query reads (predicates and output) */
    public Set<String> needed() {
        Set<String> s = new LinkedHashSet<>(predicateColumns());
        if (select.isEmpty()) {
            s.add("id");
            s.addAll(Schema.COLUMNS);
        } else {
            s.addAll(select);
        }
        return s;
    }

    /** @return the output columns (all when none were named) */
    public List<String> output() {
        if (!select.isEmpty()) {
            return select;
        }
        List<String> all = new ArrayList<>();
        all.add("id");
        all.addAll(Schema.COLUMNS);
        return all;
    }

    /**
     * Whether a predicate on a column holds for a value.
     *
     * @param column the column
     * @param value  its value in a row
     * @return true if every predicate on that column holds
     */
    public boolean test(String column, long value) {
        Long v = eq.get(column);
        if (v != null && v != value) {
            return false;
        }
        return !column.equals(rangeColumn) || (value >= rangeFrom && value <= rangeTo);
    }

    /**
     * Whether a row matches every predicate.
     *
     * @param row the row
     * @return true if it does
     */
    public boolean matches(Row row) {
        for (String c : predicateColumns()) {
            if (!test(c, row.value(c))) {
                return false;
            }
        }
        return true;
    }

    /** @return the query as JSON-ready data, in a SQL-like order */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("select", output());
        Map<String, Object> where = new LinkedHashMap<>();
        eq.forEach((c, v) -> where.put(c, c.equals("status") ? Schema.STATUS.get(v.intValue()) : v));
        if (rangeColumn != null) {
            where.put(rangeColumn, List.of(rangeFrom, rangeTo));
        }
        m.put("where", where);
        return m;
    }
}
