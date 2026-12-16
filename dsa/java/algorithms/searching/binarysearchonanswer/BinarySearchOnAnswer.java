package algorithms.searching.binarysearchonanswer;

/**
 * Binary search on the answer: when a yes/no predicate over candidate answers flips exactly
 * once (true, true, ..., true, false, ..., false), binary search finds the flip point in
 * O(log range) predicate evaluations, without any sorted array in sight.
 */
public final class BinarySearchOnAnswer {

    /** {@code floor(sqrt(Long.MAX_VALUE))}: any {@code mid} up to this squares without overflow. */
    private static final long MAX_ROOT = 3_037_000_499L;

    private BinarySearchOnAnswer() {
        // static helpers only
    }

    /**
     * Integer square root, {@code floor(sqrt(n))}: the predicate "x * x &lt;= n" is true for
     * small x and false for large x, so we search for the last x where it holds. O(log n),
     * exact (no floating point rounding).
     *
     * @param n a non-negative number
     * @return the largest x with {@code x * x <= n}
     * @throws IllegalArgumentException if {@code n} is negative
     */
    public static long integerSquareRoot(long n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be non-negative, got " + n);
        }
        // Invariant: lo satisfies the predicate, everything above hi does not.
        long lo = 0;
        long hi = Math.min(n, MAX_ROOT);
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
