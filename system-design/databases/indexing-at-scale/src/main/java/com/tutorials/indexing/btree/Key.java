package com.tutorials.indexing.btree;

import java.util.Arrays;

/**
 * An index key: one or more {@code long} columns compared left to right, like a phone book
 * sorted by surname, then first name. A secondary index appends the row id as its last part,
 * so every key is unique and duplicates of the indexed columns stay in row order (InnoDB
 * appends the primary key the same way; PostgreSQL 13+ sorts duplicates by heap position).
 *
 * <p>A key shorter than another but equal on its common prefix sorts first. That makes a
 * prefix such as {@code [42]} a lower bound for every key of user 42, and {@link #upperBound}
 * pads with {@code Long.MAX_VALUE} to get the last one.
 *
 * @author Animesh Kumar Dubey
 */
public final class Key implements Comparable<Key> {

    private final long[] parts;

    private Key(long[] parts) {
        this.parts = parts;
    }

    /**
     * A key from its parts.
     *
     * @param parts column values, most significant first
     * @return the key
     */
    public static Key of(long... parts) {
        return new Key(parts.clone());
    }

    /**
     * The largest key of the given length that starts with {@code prefix}.
     *
     * @param length the full key length
     * @param prefix the leading parts
     * @return prefix followed by {@code Long.MAX_VALUE}s
     */
    public static Key upperBound(int length, long... prefix) {
        long[] p = Arrays.copyOf(prefix, length);
        Arrays.fill(p, prefix.length, length, Long.MAX_VALUE);
        return new Key(p);
    }

    /** @return the number of parts */
    public int length() {
        return parts.length;
    }

    /**
     * One part.
     *
     * @param i position, 0 first
     * @return its value
     */
    public long part(int i) {
        return parts[i];
    }

    /** @return a copy of the parts */
    public long[] parts() {
        return parts.clone();
    }

    @Override
    public int compareTo(Key o) {
        int n = Math.min(parts.length, o.parts.length);
        for (int i = 0; i < n; i++) {
            int c = Long.compare(parts[i], o.parts[i]);
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(parts.length, o.parts.length);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Key k && Arrays.equals(parts, k.parts);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(parts);
    }

    @Override
    public String toString() {
        return Arrays.toString(parts);
    }
}
