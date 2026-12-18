package com.tutorials.indexing.table;

import com.tutorials.indexing.btree.Key;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Definition of an index on {@code orders}.
 *
 * <ul>
 *   <li>{@code columns}: the key columns, in order. Column order decides which queries can seek:
 *       any left prefix with equality predicates, then at most one range on the next column.</li>
 *   <li>{@code include}: extra columns stored in the leaf entries but not in the key (PostgreSQL
 *       {@code INCLUDE}, SQL Server included columns), so a query that only needs key, included
 *       columns and the id is answered by an index-only scan, with no heap page reads.</li>
 *   <li>{@code partialColumn = partialValue}: a partial (filtered) index holds only matching rows
 *       ({@code WHERE status = 'pending'}): smaller, cheaper to maintain, usable only by queries
 *       that have the same predicate.</li>
 * </ul>
 * A secondary index appends the row id to its key (unique keys, duplicates in id order); the
 * primary key does not.
 *
 * @param name          index name
 * @param columns       key columns
 * @param include       included (non-key) columns
 * @param partialColumn column of the partial predicate, or null
 * @param partialValue  value of the partial predicate
 * @param primary       whether this is the primary key (on "id", no row id appended)
 * @author Animesh Kumar Dubey
 */
public record IndexDef(String name, List<String> columns, List<String> include, String partialColumn,
                       long partialValue, boolean primary) {

    /** Validates names and columns. */
    public IndexDef {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,64}")) {
            throw new IllegalArgumentException("index name must be 1 to 64 letters, digits or _");
        }
        if (columns == null || columns.isEmpty() || columns.size() > 4) {
            throw new IllegalArgumentException("an index has 1 to 4 key columns");
        }
        include = include == null ? List.of() : List.copyOf(include);
        columns = List.copyOf(columns);
        for (String c : columns) {
            if (!Schema.isColumn(c) || (c.equals("id") && !primary)) {
                throw new IllegalArgumentException("unknown key column " + c);
            }
        }
        for (String c : include) {
            if (!Schema.isColumn(c) || c.equals("id") || columns.contains(c)) {
                throw new IllegalArgumentException("bad included column " + c);
            }
        }
        if (columns.stream().distinct().count() != columns.size()) {
            throw new IllegalArgumentException("a key column appears twice");
        }
        if (partialColumn != null && (!Schema.isColumn(partialColumn) || partialColumn.equals("id"))) {
            throw new IllegalArgumentException("unknown partial-index column " + partialColumn);
        }
    }

    /**
     * A plain secondary index.
     *
     * @param name    name
     * @param columns key columns
     * @return the definition
     */
    public static IndexDef on(String name, String... columns) {
        return new IndexDef(name, List.of(columns), List.of(), null, 0, false);
    }

    /**
     * The primary key on id.
     *
     * @param name name
     * @return the definition
     */
    public static IndexDef primaryKey(String name) {
        return new IndexDef(name, List.of("id"), List.of(), null, 0, true);
    }

    /**
     * A copy with included columns.
     *
     * @param cols included columns
     * @return the copy
     */
    public IndexDef including(String... cols) {
        return new IndexDef(name, columns, List.of(cols), partialColumn, partialValue, primary);
    }

    /**
     * A copy that only indexes rows where {@code column = value}.
     *
     * @param column the predicate column
     * @param value  its value
     * @return the copy
     */
    public IndexDef where(String column, long value) {
        return new IndexDef(name, columns, include, column, value, primary);
    }

    /** @return whether this is a partial index */
    public boolean partial() {
        return partialColumn != null;
    }

    /**
     * Whether a row belongs in the index.
     *
     * @param row the row
     * @return false only for rows a partial index skips
     */
    public boolean matches(Row row) {
        return partialColumn == null || row.value(partialColumn) == partialValue;
    }

    /** @return parts in a key: the columns, plus the row id for a secondary index */
    public int keyLength() {
        return columns.size() + (primary ? 0 : 1);
    }

    /**
     * The index key of a row.
     *
     * @param row the row
     * @return the key
     */
    public Key key(Row row) {
        long[] p = new long[keyLength()];
        for (int i = 0; i < columns.size(); i++) {
            p[i] = row.value(columns.get(i));
        }
        if (!primary) {
            p[columns.size()] = row.id();
        }
        return Key.of(p);
    }

    /**
     * The row id stored in a key.
     *
     * @param key an index key
     * @return the row id
     */
    public long rowId(Key key) {
        return key.part(key.length() - 1);
    }

    /** @return bytes of one key (8 per part plus a small header) */
    public int keyBytes() {
        return 8 * keyLength() + 4;
    }

    /** @return bytes of one leaf value (the heap page pointer and the included columns) */
    public int valueBytes() {
        return 6 + 8 * include.size();
    }

    /**
     * Whether every column a query needs is in this index (key, included or the id).
     *
     * @param needed the column names
     * @return true for an index-only scan
     */
    public boolean covers(Iterable<String> needed) {
        for (String c : needed) {
            if (!c.equals("id") && !columns.contains(c) && !include.contains(c)) {
                return false;
            }
        }
        return true;
    }

    /** @return the definition as JSON-ready data */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("columns", columns);
        if (!include.isEmpty()) {
            m.put("include", include);
        }
        if (partialColumn != null) {
            m.put("where", Map.of(partialColumn, partialColumn.equals("status")
                    ? Schema.STATUS.get((int) partialValue) : partialValue));
        }
        if (primary) {
            m.put("primary", true);
        }
        return m;
    }
}
