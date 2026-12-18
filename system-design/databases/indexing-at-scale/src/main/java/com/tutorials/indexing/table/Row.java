package com.tutorials.indexing.table;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One row of {@code orders}.
 *
 * @param id   the primary key
 * @param cols the eight columns in {@link Schema#COLUMNS} order
 * @author Animesh Kumar Dubey
 */
public record Row(long id, long[] cols) {

    /**
     * A column's value.
     *
     * @param column a name from {@link Schema#COLUMNS}, or "id"
     * @return its value
     */
    public long value(String column) {
        return column.equals("id") ? id : cols[Schema.index(column)];
    }

    /**
     * A copy with one column changed.
     *
     * @param column the column
     * @param value  its new value
     * @return the new row (same id)
     */
    public Row with(String column, long value) {
        long[] c = cols.clone();
        c[Schema.index(column)] = value;
        return new Row(id, c);
    }

    /** @return the row as a map, status by name */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        for (int i = 0; i < cols.length; i++) {
            String c = Schema.COLUMNS.get(i);
            m.put(c, c.equals("status") ? Schema.STATUS.get((int) cols[i]) : cols[i]);
        }
        return m;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Row r && r.id == id && Arrays.equals(r.cols, cols);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(id) * 31 + Arrays.hashCode(cols);
    }

    @Override
    public String toString() {
        return "Row" + toMap();
    }
}
