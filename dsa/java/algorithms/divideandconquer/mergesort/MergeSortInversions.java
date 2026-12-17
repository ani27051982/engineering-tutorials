package algorithms.divideandconquer.mergesort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Merge sort framed as divide and conquer: sorting while counting inversions, the pairs that
 * are out of order. O(n log n) time, O(n) extra space.
 *
 * @author Animesh Kumar Dubey
 */
public final class MergeSortInversions {

    private MergeSortInversions() {
        // static helpers only
    }

    /**
     * The sorted values and the number of inversions of the input.
     *
     * @param sorted     the input values in ascending order
     * @param inversions number of pairs {@code i < j} with {@code items[i] > items[j]}
     */
    public record Result(List<Integer> sorted, long inversions) {
    }

    /**
     * Sorts {@code items} and counts its inversions in one merge sort.
     *
     * <p>Divide: split in halves. Conquer: sort and count each half recursively. Combine: merge
     * the halves; every inversion that crosses the split is discovered there. When the merge
     * takes {@code right[j]} while {@code left[i..]} is still waiting, all of those remaining
     * left values are greater than {@code right[j]} and sit before it, so add
     * {@code left.length - i}. On a tie take from the LEFT half: equal values are not an
     * inversion, and taking left first is also what keeps the sort stable.
     *
     * <p>Recurrence T(n) = 2T(n/2) + O(n), so O(n log n) time; O(n) extra space for the merge
     * buffers. Counting by checking every pair would be O(n^2). The count can reach
     * n(n-1)/2, hence {@code long}.
     *
     * @param items the values (not modified)
     * @return the sorted values and the inversion count
     */
    public static Result mergeSortCountInversions(int[] items) {
        int[] a = items.clone();
        int[] buffer = new int[a.length];
        long inversions = sortCount(a, buffer, 0, a.length);
        List<Integer> sorted = new ArrayList<>(a.length);
        for (int v : a) {
            sorted.add(v);
        }
        return new Result(sorted, inversions);
    }

    /** Sorts {@code a[lo, hi)} in place and returns the number of inversions inside it. */
    private static long sortCount(int[] a, int[] buffer, int lo, int hi) {
        if (hi - lo <= 1) {
            return 0;
        }
        int mid = (lo + hi) >>> 1;
        long count = sortCount(a, buffer, lo, mid) + sortCount(a, buffer, mid, hi);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (a[i] <= a[j]) { // <=: a tie is not an inversion, take the left value
                buffer[k++] = a[i++];
            } else {
                count += mid - i; // a[i..mid) are all > a[j] and come before it
                buffer[k++] = a[j++];
            }
        }
        while (i < mid) {
            buffer[k++] = a[i++];
        }
        while (j < hi) {
            buffer[k++] = a[j++];
        }
        System.arraycopy(buffer, lo, a, lo, hi - lo);
        return count;
    }

    /**
     * Demo of merge sort with inversion counting: while merging, every time a value from the
     * right half is taken first it jumps over all values still waiting on the left, and each of
     * those is one inversion. Shows sorted, reversed and duplicate input, an edge case and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.divideandconquer.mergesort.MergeSortInversions}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Merge sort with inversion count ==");
        // A reversed list has the maximum n(n-1)/2 inversions; equal values are not inversions.
        for (int[] items : new int[][] {{2, 4, 1, 3, 5}, {1, 2, 3, 4}, {4, 3, 2, 1}, {2, 2, 1}}) {
            Result r = mergeSortCountInversions(items);
            System.out.println("mergeSortCountInversions(" + Arrays.toString(items) + ") -> sorted " + r.sorted() + ", inversions " + r.inversions());
        }
        // Edge case: nothing to count.
        Result empty = mergeSortCountInversions(new int[0]);
        System.out.println("mergeSortCountInversions([]) -> sorted " + empty.sorted() + ", inversions " + empty.inversions());
        try {
            mergeSortCountInversions(null);
        } catch (NullPointerException e) {
            System.out.println("mergeSortCountInversions(null) -> error: NullPointerException (an array is required)");
        }
    }
}
