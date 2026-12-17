package algorithms.searching.interpolationsearch;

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
}
