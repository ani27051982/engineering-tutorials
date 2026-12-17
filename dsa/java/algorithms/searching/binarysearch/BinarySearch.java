package algorithms.searching.binarysearch;

import java.util.List;

/**
 * Binary search on sorted data, built on one primitive: {@link #lowerBound}.
 *
 * <p>Binary search halves a sorted search range at each step, so it needs O(log n) comparisons
 * instead of O(n). "First position where the predicate becomes true" is far easier to get right
 * than ad-hoc {@code lo <= hi} loops with early returns, so {@link #binarySearch} is lower bound
 * plus one equality check. {@link #searchRotated} shows the same halving idea on a rotated list.
 *
 * @author Animesh Kumar Dubey
 */
public final class BinarySearch {

    private BinarySearch() {
        // static helpers only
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
     * Demo of binary search: the leftmost match among duplicates, the lower bound (insertion
     * point) of a missing value, search in a rotated sorted array, an edge case and a caught
     * error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.binarysearch.BinarySearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Binary search ==");
        List<Integer> sorted = List.of(1, 3, 3, 3, 5, 8, 13);
        System.out.println("binarySearch(" + sorted + ", 8) -> " + binarySearch(sorted, 8));
        // Keep searching left after a hit, so duplicates always report their first index.
        System.out.println("binarySearch(" + sorted + ", 3) -> " + binarySearch(sorted, 3) + " (leftmost of three)");
        System.out.println("binarySearch(" + sorted + ", 4) -> " + binarySearch(sorted, 4) + " (not found)");
        System.out.println("lowerBound(" + sorted + ", 4) -> " + lowerBound(sorted, 4) + " (where 4 would be inserted)");
        System.out.println("lowerBound(" + sorted + ", 99) -> " + lowerBound(sorted, 99) + " (past the end)");
        List<Integer> rotated = List.of(15, 18, 2, 3, 6, 12);
        // One half of a rotated array is always sorted; check whether the target lies in it.
        System.out.println("searchRotated(" + rotated + ", 3) -> " + searchRotated(rotated, 3));
        System.out.println("searchRotated(" + rotated + ", 18) -> " + searchRotated(rotated, 18));
        // Edge case: an empty list.
        System.out.println("binarySearch([], 1) -> " + binarySearch(List.<Integer>of(), 1) + ", lowerBound([], 1) -> " + lowerBound(List.<Integer>of(), 1));
        try {
            binarySearch(sorted, null);
        } catch (NullPointerException e) {
            System.out.println("binarySearch(list, null) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
