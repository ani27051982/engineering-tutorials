package datastructures.rangequery;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A Fenwick tree (binary indexed tree): prefix sums and point updates in O(log n), in a single
 * array of n + 1 longs. Smaller and simpler than a {@link SegmentTree}, but it only handles
 * operations that can be "subtracted" (sum yes, min no).
 *
 * <p>The tree is 1-based. With {@code lowbit(i) = i & -i} (the lowest set bit of i), slot
 * {@code tree[i]} holds the sum of the {@code lowbit(i)} values ending at position i, i.e.
 * {@code a[i - lowbit(i) + 1 .. i]} in 1-based terms. So:
 * <ul>
 *   <li>a prefix sum up to i adds {@code tree[i]}, then jumps to {@code i - lowbit(i)}: each
 *       jump clears one bit, at most log n jumps;</li>
 *   <li>adding to position i adds to {@code tree[i]}, then {@code i + lowbit(i)}, ...: exactly
 *       the slots whose ranges contain i, again at most log n.</li>
 * </ul>
 * The public API is 0-based and inclusive: {@code prefixSum(i) = a[0] + ... + a[i]}, so a
 * public index {@code i} is tree position {@code i + 1}. A plain copy of the values is kept so
 * {@link #get} is O(1) and {@link #update} can turn an assignment into a delta.
 *
 * <p>Complexity: build O(n) (each slot pushes its total to its parent once); prefixSum,
 * rangeSum, add, update O(log n); get, size O(1); toList O(n). Space O(n).
 *
 * @author Animesh Kumar Dubey
 */
public final class FenwickTree {

    private final long[] tree; // 1-based; tree[0] unused
    private final int[] values;

    /**
     * Builds the tree over {@code values} (possibly empty) in O(n). The linear build first copies
     * the values into their slots, then lets every slot add its finished total into the next slot
     * that covers it ({@code i + lowbit(i)}).
     *
     * @param values the initial array; it is copied
     */
    public FenwickTree(int[] values) {
        int n = values.length;
        this.values = values.clone();
        this.tree = new long[n + 1];
        for (int i = 1; i <= n; i++) {
            tree[i] += values[i - 1];
            int parent = i + lowbit(i);
            if (parent <= n) {
                tree[parent] += tree[i];
            }
        }
    }

    private static int lowbit(int i) {
        return i & -i; // two's complement: -i flips every bit above the lowest set bit
    }

    /**
     * {@code a[0] + ... + a[index]}, INCLUSIVE of {@code index}. O(log n).
     *
     * @param index last position included
     * @return the prefix sum
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     */
    public long prefixSum(int index) {
        Objects.checkIndex(index, values.length);
        return prefix(index + 1);
    }

    /** Sum of the first {@code count} values (tree positions 1..count); 0 when count is 0. */
    private long prefix(int count) {
        long total = 0;
        for (int i = count; i > 0; i -= lowbit(i)) {
            total += tree[i];
        }
        return total;
    }

    /**
     * Sum of {@code a[l..r]}, both ends inclusive: {@code prefix(r) - prefix(l - 1)}. O(log n).
     *
     * @param l first index
     * @param r last index
     * @return the sum
     * @throws IndexOutOfBoundsException unless {@code 0 <= l <= r < n}
     */
    public long rangeSum(int l, int r) {
        if (l < 0 || r >= values.length || l > r) {
            throw new IndexOutOfBoundsException("bad range [" + l + ", " + r + "] for size " + values.length);
        }
        return prefix(r + 1) - prefix(l);
    }

    /**
     * {@code a[index] += delta}. O(log n).
     *
     * @param index the position
     * @param delta the amount to add (may be negative)
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     * @throws ArithmeticException       if the new element does not fit in an {@code int}; the tree
     *                                   is then unchanged
     */
    public void add(int index, int delta) {
        Objects.checkIndex(index, values.length);
        addDelta(index, delta);
    }

    /**
     * The delta is a {@code long}: the difference of two {@code int}s needs 33 bits, so
     * {@link #update} could not express every change in an {@code int}.
     */
    private void addDelta(int index, long delta) {
        values[index] = Math.toIntExact(values[index] + delta); // first, so a failure changes nothing
        for (int i = index + 1; i < tree.length; i += lowbit(i)) {
            tree[i] += delta;
        }
    }

    /**
     * {@code a[index] = value}, done as {@code add(index, value - a[index])}: the tree only
     * understands deltas. O(log n).
     *
     * @param index the position
     * @param value the new value
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     */
    public void update(int index, int value) {
        Objects.checkIndex(index, values.length);
        addDelta(index, (long) value - values[index]);
    }

    /**
     * The current value at {@code index}. O(1).
     *
     * @param index the position
     * @return {@code a[index]}
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     */
    public int get(int index) {
        Objects.checkIndex(index, values.length);
        return values[index];
    }

    /**
     * Number of elements. O(1).
     *
     * @return n
     */
    public int size() {
        return values.length;
    }

    /**
     * The current array. O(n).
     *
     * @return a new list
     */
    public List<Integer> toList() {
        List<Integer> out = new ArrayList<>(values.length);
        for (int v : values) {
            out.add(v);
        }
        return out;
    }
}
