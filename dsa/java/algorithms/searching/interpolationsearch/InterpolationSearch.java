package algorithms.searching.interpolationsearch;

import java.util.ArrayList;
import java.util.List;

/**
 * Interpolation search: on sorted numbers, guess where the target should be from its
 * <em>value</em> (like opening a phone book near "S" for "Smith"), instead of always probing the
 * middle.
 *
 * <p>O(log log n) probes expected on uniformly distributed keys, O(n) worst case (e.g.
 * exponentially growing keys); O(1) extra space. It needs arithmetic on the keys, so unlike
 * binary search it works on numbers, not on arbitrary {@code Comparable}s.
 *
 * @author Animesh Kumar Dubey
 */
public final class InterpolationSearch {

    private InterpolationSearch() {
        // static helpers only
    }

    /**
     * Finds the <em>leftmost</em> index of {@code target} in an ascending list of integers.
     *
     * <p>While {@code lo <= hi} and {@code sorted[lo] <= target <= sorted[hi]}, probe
     * <pre>{@code pos = lo + (target - sorted[lo]) * (hi - lo) / (sorted[hi] - sorted[lo])}</pre>
     * i.e. assume the values grow linearly between the ends. The numerator is {@code >= 0} and the
     * denominator {@code > 0}, so integer division is a floor, and {@code pos} lands in
     * {@code [lo, hi]}. The product is computed in {@code long}. If {@code sorted[hi] ==
     * sorted[lo]} the whole range equals the target: probe {@code lo} (this also avoids dividing
     * by zero). On a hit, step left over duplicates to return the leftmost index.
     *
     * @param sorted ascending list (duplicates allowed); elements must be non-null
     * @param target value to find
     * @return the first index holding {@code target}, or -1
     */
    public static int interpolationSearch(List<Integer> sorted, int target) {
        int lo = 0;
        int hi = sorted.size() - 1;
        while (lo <= hi && sorted.get(lo) <= target && target <= sorted.get(hi)) {
            long low = sorted.get(lo);
            long high = sorted.get(hi);
            int pos = high == low
                    ? lo
                    : lo + (int) ((target - low) * (hi - lo) / (high - low));
            int value = sorted.get(pos);
            if (value == target) {
                while (pos > 0 && sorted.get(pos - 1) == target) {
                    pos--; // duplicates: walk back to the leftmost copy
                }
                return pos;
            }
            if (value < target) {
                lo = pos + 1;
            } else {
                hi = pos - 1;
            }
        }
        return -1;
    }

    /**
     * Demo of interpolation search: on evenly spread values the first probe lands on the
     * target; also a skewed list, duplicates, a miss, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.interpolationsearch.InterpolationSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Interpolation search ==");
        List<Integer> even = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            even.add(10 * i);
        }
        // Probe at lo + (target - a[lo]) * (hi - lo) / (a[hi] - a[lo]): exact for a straight line.
        System.out.println("interpolationSearch(" + even + ", 70) -> " + interpolationSearch(even, 70));
        System.out.println("interpolationSearch(" + even + ", 75) -> " + interpolationSearch(even, 75) + " (not found)");
        // Skewed data makes the estimate poor (many probes), but the answer is still right.
        List<Integer> skewed = List.of(1, 2, 3, 4, 5, 1000);
        System.out.println("interpolationSearch(" + skewed + ", 5) -> " + interpolationSearch(skewed, 5));
        System.out.println("interpolationSearch([4, 4, 4, 4], 4) -> " + interpolationSearch(List.of(4, 4, 4, 4), 4) + " (first match; equal ends must not divide by zero)");
        // Edge case: an empty list.
        System.out.println("interpolationSearch([], 3) -> " + interpolationSearch(List.of(), 3));
        try {
            interpolationSearch(null, 3);
        } catch (NullPointerException e) {
            System.out.println("interpolationSearch(null, 3) -> error: NullPointerException (no list to search)");
        }
    }
}
