package algorithms.searching.binarysearchonanswer;

/**
 * Binary search on the answer: when a yes/no predicate over candidate answers flips exactly
 * once (true, true, ..., true, false, ..., false), binary search finds the flip point in
 * O(log range) predicate evaluations, without any sorted array in sight.
 *
 * @author Animesh Kumar Dubey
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

    /**
     * Minimum ship capacity that delivers all packages, in the given order, within {@code days}
     * days. Each day the ship loads a contiguous run of packages whose total weight is at most
     * the capacity. O(n log(sum)) time, O(1) extra space.
     *
     * <p>Predicate "capacity c is enough": a greedy day count (start a new day when the next
     * package does not fit) is minimal for a given c, and a bigger ship never needs more days, so
     * the predicate flips once from false to true. The answer lies in
     * {@code [max(weights), sum(weights)]}: below the heaviest package nothing works (that
     * package never fits, and a naive greedy count would loop or miscount), and with
     * {@code sum} everything ships on day one. We search for the first capacity that works.
     *
     * @param weights package weights, all positive, in shipping order
     * @param days    number of days available, {@code >= 1}
     * @return the smallest sufficient capacity
     * @throws IllegalArgumentException if {@code weights} is empty, a weight is not positive, or
     *                                  {@code days < 1}
     */
    public static long shipWithinDays(int[] weights, int days) {
        if (weights.length == 0) {
            throw new IllegalArgumentException("weights must not be empty");
        }
        if (days < 1) {
            throw new IllegalArgumentException("days must be >= 1, got " + days);
        }
        long lo = 0;
        long hi = 0;
        for (int w : weights) {
            if (w <= 0) {
                throw new IllegalArgumentException("weights must be positive, got " + w);
            }
            lo = Math.max(lo, w);
            hi += w; // long: the sum of many ints can exceed Integer.MAX_VALUE
        }
        // Invariant: hi is feasible; every capacity below lo is infeasible.
        while (lo < hi) {
            long mid = lo + (hi - lo) / 2;
            if (daysNeeded(weights, mid) <= days) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    /** Days a greedy loader needs with this capacity ({@code capacity >= max(weights)}). */
    private static int daysNeeded(int[] weights, long capacity) {
        int days = 1;
        long load = 0;
        for (int w : weights) {
            if (load + w > capacity) {
                days++;
                load = 0;
            }
            load += w;
        }
        return days;
    }

    /**
     * Koko eating bananas: the minimum integer eating speed {@code k} (bananas per hour) that
     * finishes every pile within {@code h} hours. A pile of {@code p} bananas takes
     * {@code ceil(p / k)} hours (she never moves to another pile within an hour).
     * O(n log(max pile)) time, O(1) extra space.
     *
     * <p>Hours needed only go down as {@code k} goes up, so "speed k is enough" flips once. At
     * {@code k = max(piles)} every pile takes one hour, which fits because {@code h >= n}; we
     * search {@code [1, max(piles)]} for the first speed that works. {@code ceil(p / k)} is
     * computed as {@code (p + k - 1) / k} in {@code long} integers; a floating-point
     * {@code Math.ceil((double) p / k)} is a classic source of off-by-one errors on huge piles.
     *
     * @param piles pile sizes, all positive
     * @param h     hours available, at least one per pile
     * @return the smallest sufficient speed
     * @throws IllegalArgumentException if {@code piles} is empty, a pile is not positive, or
     *                                  {@code h < piles.length}
     */
    public static int minEatingSpeed(int[] piles, long h) {
        if (piles.length == 0) {
            throw new IllegalArgumentException("piles must not be empty");
        }
        if (h < piles.length) {
            throw new IllegalArgumentException("each pile needs at least one hour: h = " + h
                    + " < " + piles.length + " piles");
        }
        int lo = 1;
        int hi = 1;
        for (int p : piles) {
            if (p <= 0) {
                throw new IllegalArgumentException("piles must be positive, got " + p);
            }
            hi = Math.max(hi, p);
        }
        // Invariant: hi is fast enough; every speed below lo is too slow.
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (hoursNeeded(piles, mid) <= h) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    /** Total hours at speed {@code k}: the sum of {@code ceil(p / k)}, in exact integer arithmetic. */
    private static long hoursNeeded(int[] piles, int k) {
        long hours = 0;
        for (int p : piles) {
            hours += ((long) p + k - 1) / k;
        }
        return hours;
    }

    /**
     * Demo of binary search on the answer: integer square root, the smallest ship capacity that
     * moves all packages in time, and the slowest eating speed that finishes all piles in time.
     * Each searches a range of candidate answers for the point where a monotonic "is this
     * enough?" test flips from false to true. Ends with an edge case and caught errors.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Binary search on the answer ==");
        System.out.println("integerSquareRoot(17) -> " + integerSquareRoot(17) + " (4 * 4 <= 17 < 5 * 5)");
        // Large n: the search range is capped at the largest root whose square fits in a long,
        // so mid * mid never overflows.
        System.out.println("integerSquareRoot(Long.MAX_VALUE) -> " + integerSquareRoot(Long.MAX_VALUE));
        int[] weights = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
        // Capacity c is enough if a greedy left-to-right loading needs <= days; that test is monotonic in c.
        System.out.println("shipWithinDays([1..10], 5) -> " + shipWithinDays(weights, 5));
        System.out.println("shipWithinDays([1..10], 1) -> " + shipWithinDays(weights, 1) + " (everything in one day: the total)");
        System.out.println("minEatingSpeed([3, 6, 7, 11], 8) -> " + minEatingSpeed(new int[] {3, 6, 7, 11}, 8));
        // Edge case: exactly one hour per pile forces the speed up to the biggest pile.
        System.out.println("minEatingSpeed([3, 6, 7, 11], 4) -> " + minEatingSpeed(new int[] {3, 6, 7, 11}, 4));
        try {
            integerSquareRoot(-1);
        } catch (IllegalArgumentException e) {
            System.out.println("integerSquareRoot(-1) -> error: " + e.getMessage());
        }
        try {
            minEatingSpeed(new int[] {3, 6, 7, 11}, 3);
        } catch (IllegalArgumentException e) {
            System.out.println("minEatingSpeed([3, 6, 7, 11], 3) -> error: " + e.getMessage());
        }
    }
}
