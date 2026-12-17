package datastructures.rangequery;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A segment tree over an integer array: range sum and range minimum over any inclusive range
 * {@code [l, r]} in O(log n), with point assignment {@code a[i] = value} in O(log n).
 *
 * <p>A prefix-sum array answers range sums in O(1) but needs O(n) to rebuild after one change;
 * a plain array is O(1) to change but O(n) to sum. The segment tree balances both at O(log n).
 *
 * <p>Layout: a binary tree stored in arrays, node 1 is the root covering {@code [0, n-1]}; node
 * {@code k} covering {@code [lo, hi]} has children {@code 2k} covering {@code [lo, mid]} and
 * {@code 2k+1} covering {@code [mid+1, hi]}, with {@code mid = (lo + hi) / 2}. Each node stores
 * the sum and the minimum of its segment. Because the halves are split at the midpoint, any
 * {@code n} works (not just powers of two), and 4n slots are always enough.
 *
 * <p>Query: a node whose segment lies inside {@code [l, r]} answers for its whole segment; one
 * outside it contributes nothing; a partial overlap asks both children. At most four nodes per
 * level are visited, so O(log n). Sums are {@code long} so that many {@code int}s cannot overflow.
 *
 * <p>Invariant: {@code sum[k] = sum[2k] + sum[2k+1]} and {@code min[k] = min(min[2k],
 * min[2k+1])} for every internal node; leaves hold the values.
 *
 * <p>Complexity: build O(n); rangeSum, rangeMin, update O(log n); get, size O(1); toList O(n).
 * Space O(4n).
 *
 * @author Animesh Kumar Dubey
 */
public final class SegmentTree {

    private final int n;
    private final int[] values; // the plain array, for get/toList
    private final long[] sum;
    private final int[] min;

    /**
     * Builds the tree bottom-up over {@code values} (possibly empty). O(n).
     *
     * @param values the initial array; it is copied
     */
    public SegmentTree(int[] values) {
        this.n = values.length;
        this.values = values.clone();
        this.sum = new long[Math.max(1, 4 * n)];
        this.min = new int[Math.max(1, 4 * n)];
        if (n > 0) {
            build(1, 0, n - 1);
        }
    }

    private void build(int node, int lo, int hi) {
        if (lo == hi) {
            sum[node] = values[lo];
            min[node] = values[lo];
            return;
        }
        int mid = (lo + hi) >>> 1;
        build(2 * node, lo, mid);
        build(2 * node + 1, mid + 1, hi);
        pull(node);
    }

    /** Recomputes an internal node from its two children. */
    private void pull(int node) {
        sum[node] = sum[2 * node] + sum[2 * node + 1];
        min[node] = Math.min(min[2 * node], min[2 * node + 1]);
    }

    /**
     * Sum of {@code a[l..r]}, both ends inclusive. O(log n).
     *
     * @param l first index
     * @param r last index
     * @return the sum
     * @throws IndexOutOfBoundsException unless {@code 0 <= l <= r < n} (so any range on an empty
     *                                   tree is an error)
     */
    public long rangeSum(int l, int r) {
        checkRange(l, r);
        return sum(1, 0, n - 1, l, r);
    }

    private long sum(int node, int lo, int hi, int l, int r) {
        if (r < lo || hi < l) {
            return 0; // disjoint: contributes nothing
        }
        if (l <= lo && hi <= r) {
            return sum[node]; // fully covered: the node already knows the answer
        }
        int mid = (lo + hi) >>> 1;
        return sum(2 * node, lo, mid, l, r) + sum(2 * node + 1, mid + 1, hi, l, r);
    }

    /**
     * Minimum of {@code a[l..r]}, both ends inclusive. O(log n).
     *
     * @param l first index
     * @param r last index
     * @return the minimum
     * @throws IndexOutOfBoundsException unless {@code 0 <= l <= r < n}
     */
    public int rangeMin(int l, int r) {
        checkRange(l, r);
        return min(1, 0, n - 1, l, r);
    }

    private int min(int node, int lo, int hi, int l, int r) {
        if (r < lo || hi < l) {
            return Integer.MAX_VALUE; // neutral element of min
        }
        if (l <= lo && hi <= r) {
            return min[node];
        }
        int mid = (lo + hi) >>> 1;
        return Math.min(min(2 * node, lo, mid, l, r), min(2 * node + 1, mid + 1, hi, l, r));
    }

    /**
     * ASSIGNS {@code a[index] = value} (not "add"): the leaf is overwritten and every ancestor is
     * recomputed from its children on the way back up. O(log n).
     *
     * @param index the position
     * @param value the new value
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     */
    public void update(int index, int value) {
        Objects.checkIndex(index, n);
        values[index] = value;
        update(1, 0, n - 1, index, value);
    }

    private void update(int node, int lo, int hi, int index, int value) {
        if (lo == hi) {
            sum[node] = value;
            min[node] = value;
            return;
        }
        int mid = (lo + hi) >>> 1;
        if (index <= mid) {
            update(2 * node, lo, mid, index, value);
        } else {
            update(2 * node + 1, mid + 1, hi, index, value);
        }
        pull(node);
    }

    /**
     * The current value at {@code index}. O(1).
     *
     * @param index the position
     * @return {@code a[index]}
     * @throws IndexOutOfBoundsException unless {@code 0 <= index < n}
     */
    public int get(int index) {
        Objects.checkIndex(index, n);
        return values[index];
    }

    /**
     * Number of elements. O(1).
     *
     * @return n
     */
    public int size() {
        return n;
    }

    /**
     * The current array. O(n).
     *
     * @return a new list
     */
    public List<Integer> toList() {
        List<Integer> out = new ArrayList<>(n);
        for (int v : values) {
            out.add(v);
        }
        return out;
    }

    private void checkRange(int l, int r) {
        if (l < 0 || r >= n || l > r) {
            throw new IndexOutOfBoundsException("bad range [" + l + ", " + r + "] for size " + n);
        }
    }

    /**
     * Demo of the range-query lesson: a segment tree (range sum and range minimum) and a Fenwick
     * tree (prefix and range sums) over the same array, with point updates, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.rangequery.SegmentTree}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        int[] values = {5, -2, 7, 0, 3};
        System.out.println("== Segment tree ==");
        SegmentTree st = new SegmentTree(values);
        System.out.println("build from " + Arrays.toString(values) + " -> " + st.toList());
        System.out.println("rangeSum(1, 3) -> " + st.rangeSum(1, 3) + " (inclusive bounds)");
        System.out.println("rangeMin(0, 4) -> " + st.rangeMin(0, 4));
        // A point update fixes only the O(log n) nodes on the path from that leaf to the root.
        st.update(1, 10);
        System.out.println("update(1, 10) -> " + st.toList() + ", rangeMin(0, 4) now " + st.rangeMin(0, 4) + ", rangeSum(1, 3) now " + st.rangeSum(1, 3));
        System.out.println("get(1) -> " + st.get(1) + ", size -> " + st.size());

        System.out.println("== Fenwick tree ==");
        FenwickTree ft = new FenwickTree(values);
        System.out.println("build from " + Arrays.toString(values) + " -> prefixSum(2) " + ft.prefixSum(2) + " (5 - 2 + 7)");
        // add is a delta; update sets the value (it adds the difference under the hood).
        ft.add(0, 1);
        System.out.println("add(0, 1) -> " + ft.toList() + ", rangeSum(0, 1) " + ft.rangeSum(0, 1));
        ft.update(4, 10);
        System.out.println("update(4, 10) -> " + ft.toList() + ", rangeSum(2, 4) " + ft.rangeSum(2, 4));
        // Edge case: a range of one element is just that element.
        System.out.println("rangeSum(3, 3) -> " + ft.rangeSum(3, 3) + ", get(3) -> " + ft.get(3));
        try {
            st.rangeSum(3, 1);
        } catch (IndexOutOfBoundsException e) {
            System.out.println("rangeSum(3, 1) -> error: " + e.getMessage());
        }
    }
}
