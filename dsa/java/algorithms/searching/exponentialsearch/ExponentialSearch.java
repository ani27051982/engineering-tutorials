package algorithms.searching.exponentialsearch;

import algorithms.searching.binarysearch.BinarySearch;

import java.util.ArrayList;
import java.util.List;

/**
 * Exponential (galloping) search: double a bound {@code 1, 2, 4, 8, ...} until it passes the
 * target, then binary search the last doubling interval.
 *
 * <p>O(log i) comparisons where {@code i} is the answer's position, O(1) extra space. Better than
 * plain binary search when the target is near the front, and it works on lists whose length is
 * unknown or unbounded. Timsort's galloping mode uses the same idea.
 *
 * @author Animesh Kumar Dubey
 */
public final class ExponentialSearch {

    private ExponentialSearch() {
        // static helpers only
    }

    /**
     * Finds the <em>leftmost</em> index of {@code target} in an ascending list.
     *
     * <p>{@code bound = 1}; while {@code bound < n} and {@code sorted[bound] < target}, double it.
     * At the end, everything before {@code bound / 2} is smaller than the target (we passed it),
     * and either {@code bound >= n} or {@code sorted[bound] >= target}. So the leftmost
     * occurrence, if any, is in {@code [bound / 2, min(bound, n - 1)]}, an interval of at most
     * {@code i} elements. A lower bound over that interval ({@link BinarySearch#lowerBound} on a
     * {@code subList} view, no copy) finds it in O(log i). Index 0 is never skipped: when
     * {@code sorted[1] >= target} the interval is {@code [0, 1]}.
     *
     * @param sorted ascending list (duplicates allowed); elements must be non-null
     * @param target value to find
     * @param <T>    element type
     * @return the first index holding {@code target}, or -1
     */
    public static <T extends Comparable<? super T>> int exponentialSearch(List<? extends T> sorted, T target) {
        int n = sorted.size();
        if (n == 0) {
            return -1;
        }
        long bound = 1; // long: doubling past Integer.MAX_VALUE must not wrap around
        while (bound < n && sorted.get((int) bound).compareTo(target) < 0) {
            bound *= 2;
        }
        int from = (int) (bound / 2);
        int to = (int) Math.min(bound, n - 1) + 1; // exclusive
        int i = from + BinarySearch.lowerBound(sorted.subList(from, to), target);
        return i < to && sorted.get(i).compareTo(target) == 0 ? i : -1;
    }

    /**
     * Demo of exponential search: doubles a bound (1, 2, 4, 8, ...) until it passes the target,
     * then binary searches that range, which is fast when the target is near the front. Shows a
     * hit, duplicates, a miss, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.exponentialsearch.ExponentialSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Exponential search ==");
        List<Integer> sorted = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            sorted.add(i * 2); // 0, 2, ..., 198
        }
        System.out.println("list -> 0, 2, 4, ..., 198 (100 values)");
        // 6 is at index 3: the bound only grows to 4 before the binary search, whatever the length.
        System.out.println("exponentialSearch(list, 6) -> " + exponentialSearch(sorted, 6));
        System.out.println("exponentialSearch(list, 150) -> " + exponentialSearch(sorted, 150));
        System.out.println("exponentialSearch(list, 151) -> " + exponentialSearch(sorted, 151) + " (not found)");
        System.out.println("exponentialSearch([1, 3, 3, 3, 9], 3) -> " + exponentialSearch(List.of(1, 3, 3, 3, 9), 3) + " (first match)");
        // Edge case: an empty list.
        System.out.println("exponentialSearch([], 1) -> " + exponentialSearch(List.<Integer>of(), 1));
        try {
            exponentialSearch(sorted, null);
        } catch (NullPointerException e) {
            System.out.println("exponentialSearch(list, null) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
