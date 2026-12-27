package com.tutorials.indexing.table;

import java.util.List;

/**
 * The one table of the lesson, {@code orders}: an id plus eight {@code long} columns.
 *
 * <ul>
 *   <li>{@code userId}: who ordered (uniform over the users, about 5 orders each: very selective)</li>
 *   <li>{@code status}: 0 paid (70%), 1 shipped (20%), 2 pending (8%), 3 cancelled (2%)</li>
 *   <li>{@code createdAt}: seconds, increasing with the id (correlated with the physical order)</li>
 *   <li>{@code amount}: cents, uniform 100 to 100,000</li>
 *   <li>{@code country}, {@code productId}, {@code sellerId}, {@code coupon} (0 for 95% of orders)</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Schema {

    /** Column names, in storage order (the id is separate). */
    public static final List<String> COLUMNS = List.of("userId", "status", "createdAt", "amount", "country",
            "productId", "sellerId", "coupon");

    /** Names of the status codes 0 to 3. */
    public static final List<String> STATUS = List.of("paid", "shipped", "pending", "cancelled");

    /** Status code of pending orders. */
    public static final long PENDING = 2;

    /** Bytes of one heap row (header, id, eight columns, padding), so 33 rows fit a 4 KiB page. */
    public static final int ROW_BYTES = 120;

    private Schema() {
    }

    /**
     * Position of a column.
     *
     * @param column its name; "id" is not a stored column
     * @return 0 to 7
     * @throws IllegalArgumentException for an unknown column
     */
    public static int index(String column) {
        int i = COLUMNS.indexOf(column);
        if (i < 0) {
            throw new IllegalArgumentException("unknown column " + column + "; columns are id and " + COLUMNS);
        }
        return i;
    }

    /**
     * Whether a name is a column (the id included).
     *
     * @param column the name
     * @return true for id or a stored column
     */
    public static boolean isColumn(String column) {
        return column.equals("id") || COLUMNS.contains(column);
    }

    /**
     * Status code from a name or a number.
     *
     * @param s "pending" or "2"
     * @return the code
     */
    public static long status(String s) {
        int i = STATUS.indexOf(s);
        if (i >= 0) {
            return i;
        }
        for (int code = 0; code < STATUS.size(); code++) {
            if (s.equals(String.valueOf(code))) {
                return code;
            }
        }
        throw new IllegalArgumentException("status must be one of " + STATUS);
    }
}
