package algorithms.searching.ternarysearch;

import java.util.List;
import java.util.NoSuchElementException;

/**
 * Ternary search: find the peak of a <em>unimodal</em> sequence (strictly increasing, then
 * strictly decreasing) by comparing two interior points and discarding a third of the range.
 *
 * <p>O(log n) comparisons (log base 3/2), O(1) extra space. The same idea finds the maximum of a
 * unimodal function over real numbers, where it is most often used.
 *
 * @author Animesh Kumar Dubey
 */
public final class TernarySearch {

    private TernarySearch() {
        // static helpers only
    }

    /**
     * Returns the index of the maximum of a strictly unimodal list.
     *
     * <p>Precondition: strictly increasing, then strictly decreasing; either part may be empty,
     * so a strictly monotone list qualifies. While the range {@code [lo, hi]} has more than three
     * elements, take {@code m1 = lo + (hi - lo) / 3} and {@code m2 = hi - (hi - lo) / 3}:
     * <ul>
     *   <li>{@code a[m1] < a[m2]}: {@code m1} is on the rising slope, so the peak is right of
     *       {@code m1}: {@code lo = m1 + 1}.</li>
     *   <li>otherwise {@code m2} is on the falling slope (or the peak lies strictly between
     *       them when they are equal), so the peak is left of {@code m2}: {@code hi = m2 - 1}.</li>
     * </ul>
     * The last at most three candidates are scanned, returning the first index of the largest.
     *
     * <p>Plateaus (equal neighbours) break the precondition: the result stays deterministic but
     * may not be the maximum, e.g. {@code [0,0,0,0,0,0,0,9,0]} gives 0. Plateaus are not detected.
     *
     * @param unimodal a strictly unimodal list; elements must be non-null
     * @param <T>      element type
     * @return the index of the maximum
     * @throws NoSuchElementException if the list is empty (there is no maximum)
     */
    public static <T extends Comparable<? super T>> int ternarySearch(List<? extends T> unimodal) {
        if (unimodal.isEmpty()) {
            throw new NoSuchElementException("an empty list has no maximum");
        }
        int lo = 0;
        int hi = unimodal.size() - 1;
        while (hi - lo > 2) {
            int m1 = lo + (hi - lo) / 3;
            int m2 = hi - (hi - lo) / 3;
            if (unimodal.get(m1).compareTo(unimodal.get(m2)) < 0) {
                lo = m1 + 1;
            } else {
                hi = m2 - 1;
            }
        }
        int best = lo;
        for (int i = lo + 1; i <= hi; i++) {
            if (unimodal.get(i).compareTo(unimodal.get(best)) > 0) {
                best = i;
            }
        }
        return best;
    }

    /**
     * Demo of ternary search: finds the peak of a unimodal list (strictly rising, then strictly
     * falling) by discarding a third each step. Also a peak at either end, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.ternarysearch.TernarySearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Ternary search ==");
        List<Integer> hill = List.of(1, 4, 8, 12, 9, 5, 2);
        // Compare a[m1] and a[m2]: the smaller side cannot hold the peak, so drop that third.
        System.out.println("ternarySearch(" + hill + ") -> index " + ternarySearch(hill) + " (value 12)");
        System.out.println("ternarySearch([1, 2, 3, 4]) -> " + ternarySearch(List.of(1, 2, 3, 4)) + " (rising only: peak at the end)");
        System.out.println("ternarySearch([9, 7, 3]) -> " + ternarySearch(List.of(9, 7, 3)) + " (falling only: peak at the start)");
        // Edge case: a single element is its own peak.
        System.out.println("ternarySearch([42]) -> " + ternarySearch(List.of(42)));
        try {
            ternarySearch(List.<Integer>of());
        } catch (NoSuchElementException e) {
            System.out.println("ternarySearch([]) -> error: " + e.getMessage());
        }
    }
}
