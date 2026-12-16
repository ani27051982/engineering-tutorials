package algorithms.searching;

import java.util.List;
import java.util.Objects;

/**
 * Linear search, binary search and two binary-search variations.
 *
 * <p>Binary search halves a sorted search range at each step, so it needs O(log n)
 * comparisons instead of O(n). All binary searches here are built on one primitive,
 * {@link #lowerBound}, because "first position where the predicate becomes true" is far
 * easier to get right than ad-hoc {@code lo <= hi} loops with early returns.
 */
public final class Searching {

    private Searching() {
        // static helpers only
    }

    /**
     * Scans left to right for {@code target}. Works on unsorted data. O(n).
     *
     * @param items  the values to scan
     * @param target the value to find (compared with {@link Objects#equals})
     * @param <T>    element type
     * @return index of the first match, or -1
     */
    public static <T> int linearSearch(List<? extends T> items, T target) {
        for (int i = 0; i < items.size(); i++) {
            if (Objects.equals(items.get(i), target)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Finds the <em>leftmost</em> index of {@code target} in an ascending list. O(log n).
     *
     * <p>Returning the leftmost match (not "any" match) makes the result deterministic when
     * there are duplicates.
     *
     * @param sorted ascending list
     * @param target value to find
     * @param <T>    element type
     * @return the first index holding {@code target}, or -1
     */
    public static <T extends Comparable<? super T>> int binarySearch(List<? extends T> sorted, T target) {
        int i = lowerBound(sorted, target);
        return i < sorted.size() && sorted.get(i).compareTo(target) == 0 ? i : -1;
    }

    /**
     * First index {@code i} with {@code sorted[i] >= target}; {@code sorted.size()} if every
     * element is smaller. This is also the position where {@code target} could be inserted
     * while keeping the list sorted. O(log n).
     *
     * @param sorted ascending list
     * @param target value to compare against
     * @param <T>    element type
     * @return an index in {@code [0, size]}
     */
    public static <T extends Comparable<? super T>> int lowerBound(List<? extends T> sorted, T target) {
        // Invariant: everything before lo is < target; everything from hi on is >= target.
        int lo = 0;
        int hi = sorted.size();
        while (lo < hi) {
            // Not (lo + hi) / 2: that sum overflows int for huge ranges (a real bug that lived
            // in java.util.Arrays.binarySearch for nine years).
            int mid = lo + (hi - lo) / 2;
            if (sorted.get(mid).compareTo(target) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * Searches an ascending list of <em>distinct</em> values that was rotated (e.g.
     * {@code [4, 5, 6, 7, 0, 1, 2]}). O(log n).
     *
     * <p>Key observation: when we cut the range at {@code mid}, at least one half is sorted.
     * We can test in O(1) whether the target lies in that sorted half and discard the other.
     *
     * @param rotated a rotated ascending list without duplicates
     * @param target  value to find
     * @return its index, or -1
     */
    public static int searchRotated(List<Integer> rotated, int target) {
        int lo = 0;
        int hi = rotated.size() - 1;
        while (lo <= hi) {
            int mid = lo + (hi - lo) / 2;
            int midValue = rotated.get(mid);
            if (midValue == target) {
                return mid;
            }
            if (rotated.get(lo) <= midValue) { // left half [lo, mid] is sorted
                if (rotated.get(lo) <= target && target < midValue) {
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            } else { // right half [mid, hi] is sorted
                if (midValue < target && target <= rotated.get(hi)) {
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
        }
        return -1;
    }

    /**
     * Integer square root, {@code floor(sqrt(n))}, by <em>binary search on the answer</em>: the
     * predicate "x * x &lt;= n" is true for small x and false for large x, so we search for the
     * last x where it holds. O(log n), exact (no floating point rounding).
     *
     * @param n a non-negative number
     * @return the largest x with {@code x * x <= n}
     * @throws IllegalArgumentException if {@code n} is negative
     */
    public static long integerSquareRoot(long n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be non-negative, got " + n);
        }
        long lo = 0;
        long hi = Math.min(n, 3_037_000_499L); // floor(sqrt(Long.MAX_VALUE)): mid * mid cannot overflow
        while (lo < hi) {
            long mid = lo + (hi - lo + 1) / 2; // round up so lo = mid always makes progress
            if (mid * mid <= n) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }
}
