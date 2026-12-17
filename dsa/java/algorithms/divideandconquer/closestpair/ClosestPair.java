package algorithms.divideandconquer.closestpair;

import java.util.Arrays;
import java.util.Comparator;

/**
 * Closest pair of points in the plane by divide and conquer. Returns the SQUARED distance, an
 * exact integer for integer coordinates. O(n log n) time, O(n) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class ClosestPair {

    private ClosestPair() {
        // static helpers only
    }

    /**
     * Squared Euclidean distance between the two closest points.
     *
     * <ol>
     *   <li>Sort the points by x (then y).</li>
     *   <li>Divide at the middle point (remember its x, {@code midX}); solve both halves
     *       recursively; {@code best} = the smaller answer. Three or fewer points are solved by
     *       brute force.</li>
     *   <li>Combine: a closer pair must straddle the split, so both points lie within
     *       {@code sqrt(best)} of the split line, i.e. {@code (x - midX)^2 < best}. Take that
     *       strip in y order and compare each point with the following ones only while
     *       {@code (dy)^2 < best}; a packing argument shows that is at most ~7 points.</li>
     * </ol>
     * Each call also leaves its range sorted by y, by merging its two y-sorted halves like merge
     * sort does, so the strip comes out in y order without sorting at every level. Squared
     * distances keep everything in exact integer arithmetic; duplicate points give 0.
     *
     * <p>T(n) = 2T(n/2) + O(n) gives O(n log n) time, O(n) space. Brute force is O(n^2).
     *
     * @param points rows {@code {x, y}} (not modified)
     * @return the smallest squared distance between two different input points
     * @throws IllegalArgumentException if there are fewer than two points or a row is not {x, y}
     */
    public static long closestPair(int[][] points) {
        if (points.length < 2) {
            throw new IllegalArgumentException("need at least two points, got " + points.length);
        }
        long[][] pts = new long[points.length][];
        for (int i = 0; i < points.length; i++) {
            if (points[i].length != 2) {
                throw new IllegalArgumentException("each point is {x, y}");
            }
            pts[i] = new long[] {points[i][0], points[i][1]};
        }
        Arrays.sort(pts, BY_X);
        return solve(pts, new long[pts.length][], 0, pts.length);
    }

    private static final Comparator<long[]> BY_X =
            Comparator.<long[]>comparingLong(p -> p[0]).thenComparingLong(p -> p[1]);
    private static final Comparator<long[]> BY_Y = Comparator.comparingLong(p -> p[1]);

    /**
     * Closest squared distance among {@code pts[lo, hi)} (at least two points, sorted by x on
     * entry); on return that range is sorted by y.
     */
    private static long solve(long[][] pts, long[][] buffer, int lo, int hi) {
        if (hi - lo <= 3) {
            long best = Long.MAX_VALUE;
            for (int i = lo; i < hi; i++) {
                for (int j = i + 1; j < hi; j++) {
                    best = Math.min(best, squaredDistance(pts[i], pts[j]));
                }
            }
            Arrays.sort(pts, lo, hi, BY_Y);
            return best;
        }
        int mid = (lo + hi) >>> 1;
        long midX = pts[mid][0]; // read before the recursion re-sorts the halves by y
        long best = Math.min(solve(pts, buffer, lo, mid), solve(pts, buffer, mid, hi));
        mergeByY(pts, buffer, lo, mid, hi);
        int stripSize = 0;
        for (int i = lo; i < hi; i++) {
            long dx = pts[i][0] - midX;
            if (dx * dx < best) {
                buffer[stripSize++] = pts[i]; // the buffer is free again after the merge
            }
        }
        for (int i = 0; i < stripSize; i++) {
            for (int j = i + 1; j < stripSize; j++) {
                long dy = buffer[j][1] - buffer[i][1];
                if (dy * dy >= best) {
                    break; // in y order: every later point is even farther away vertically
                }
                best = Math.min(best, squaredDistance(buffer[i], buffer[j]));
            }
        }
        return best;
    }

    /** Merges the y-sorted runs {@code pts[lo, mid)} and {@code pts[mid, hi)}. */
    private static void mergeByY(long[][] pts, long[][] buffer, int lo, int mid, int hi) {
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            buffer[k++] = pts[i][1] <= pts[j][1] ? pts[i++] : pts[j++];
        }
        while (i < mid) {
            buffer[k++] = pts[i++];
        }
        while (j < hi) {
            buffer[k++] = pts[j++];
        }
        System.arraycopy(buffer, lo, pts, lo, hi - lo);
    }

    private static long squaredDistance(long[] p, long[] q) {
        long dx = p[0] - q[0];
        long dy = p[1] - q[1];
        return dx * dx + dy * dy;
    }

    /**
     * Demo of the divide-and-conquer closest pair: the smallest squared distance among a few
     * points (a pair straddling the split line included), duplicate points, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.divideandconquer.closestpair.ClosestPair}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Closest pair of points ==");
        int[][] points = {{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}};
        // Squared distances stay exact integers; take the square root only for display.
        long best = closestPair(points);
        System.out.println("closestPair(" + Arrays.deepToString(points) + ") -> " + best + " (distance " + Math.sqrt(best) + ", (2, 3) and (3, 4))");
        // (4, 0) and (5, 0) end up in different halves: only the strip check finds them.
        int[][] straddle = {{0, 0}, {4, 0}, {5, 0}, {10, 0}};
        System.out.println("closestPair(" + Arrays.deepToString(straddle) + ") -> " + closestPair(straddle) + " (found in the strip around the split)");
        System.out.println("closestPair([[1, 1], [7, 7], [1, 1]]) -> " + closestPair(new int[][] {{1, 1}, {7, 7}, {1, 1}}) + " (duplicate points)");
        // Edge case: exactly two points.
        System.out.println("closestPair([[0, 0], [3, 4]]) -> " + closestPair(new int[][] {{0, 0}, {3, 4}}));
        try {
            closestPair(new int[][] {{1, 2}});
        } catch (IllegalArgumentException e) {
            System.out.println("closestPair(one point) -> error: " + e.getMessage());
        }
    }
}
