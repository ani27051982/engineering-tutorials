package algorithms.sorting.timsort;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A simplified Timsort: find natural runs, extend short runs to {@link #MIN_RUN} elements with
 * binary insertion sort, and merge runs from a stack that keeps their lengths balanced.
 *
 * <p>O(n log n) worst case, O(n) on already sorted (or reverse-sorted) input, O(n) extra space,
 * stable. This is the algorithm behind Python's {@code sorted} and Java's
 * {@code List.sort} for objects, minus galloping mode (a speed optimisation that never changes
 * the output). The method returns a <strong>new</strong> list and never modifies its input.
 *
 * @author Animesh Kumar Dubey
 */
public final class TimSort {

    /**
     * Minimum run length. Fixed at 32 to keep the lesson simple; real Timsort picks a value in
     * {@code [32, 64]} from {@code n} so that the number of runs is close to a power of two.
     */
    public static final int MIN_RUN = 32;

    /**
     * One run on the stack: the sorted slice {@code a[start, start + length)}.
     *
     * @param start  first index of the run
     * @param length number of elements in the run
     */
    private record Run(int start, int length) {
    }

    private TimSort() {
        // static helpers only
    }

    /**
     * Sorts ascending with Timsort.
     *
     * <ol>
     *   <li><b>Natural runs.</b> From the current position take the longest non-descending run
     *       ({@code a[i] <= a[i+1]}) or <em>strictly</em> descending run ({@code a[i] > a[i+1]});
     *       a descending run is reversed in place. Reversing a run with equal neighbours would
     *       swap equal keys, which is why only strictly descending runs qualify.</li>
     *   <li><b>Minimum length.</b> A run shorter than {@code min(MIN_RUN, remaining)} is extended
     *       with binary insertion sort, inserting each element after any equal keys (upper bound)
     *       so the sort stays stable.</li>
     *   <li><b>Balanced merging.</b> Runs are pushed on a stack. With run lengths
     *       {@code ..., W, Z, Y, X} (X on top) the stack must satisfy {@code Z > Y + X},
     *       {@code W > Z + Y} and {@code Y > X}; while it does not, Y is merged with the smaller of
     *       its neighbours. The lengths then grow at least like Fibonacci numbers, so the stack
     *       stays O(log n) deep and every merge is between runs of similar size. (The
     *       {@code W} check is the 2015 fix: the original rule only checked the top three.)</li>
     * </ol>
     * Merges always take from the left run on ties, which together with the rules above makes
     * the whole sort stable.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @param <T>   element type
     * @return a new ascending list
     */
    public static <T extends Comparable<? super T>> List<T> timSort(List<T> input) {
        List<T> a = new ArrayList<>(input);
        int n = a.size();
        List<Run> runs = new ArrayList<>(); // used as a stack: the top is the last element
        int lo = 0;
        while (lo < n) {
            int hi = naturalRunEnd(a, lo);
            int forced = Math.min(lo + MIN_RUN, n);
            if (hi < forced) {
                binaryInsertionSort(a, lo, forced, hi);
                hi = forced;
            }
            runs.add(new Run(lo, hi - lo));
            mergeCollapse(a, runs);
            lo = hi;
        }
        // Force-collapse what is left, always merging the middle run with its smaller neighbour.
        while (runs.size() > 1) {
            int k = runs.size() - 2;
            if (k > 0 && runs.get(k - 1).length() < runs.get(k + 1).length()) {
                k--;
            }
            mergeAt(a, runs, k);
        }
        return a;
    }

    /**
     * Finds the natural run starting at {@code lo}, reversing it if it is strictly descending.
     *
     * @return the exclusive end of the run (at least {@code lo + 1})
     */
    private static <T extends Comparable<? super T>> int naturalRunEnd(List<T> a, int lo) {
        int n = a.size();
        int hi = lo + 1;
        if (hi == n) {
            return hi;
        }
        if (a.get(hi).compareTo(a.get(lo)) < 0) { // strictly descending
            while (hi + 1 < n && a.get(hi + 1).compareTo(a.get(hi)) < 0) {
                hi++;
            }
            Collections.reverse(a.subList(lo, hi + 1));
        } else { // non-descending
            while (hi + 1 < n && a.get(hi + 1).compareTo(a.get(hi)) >= 0) {
                hi++;
            }
        }
        return hi + 1;
    }

    /**
     * {@code a[lo, start)} is sorted; inserts {@code a[start, hi)} one by one. Binary search finds
     * the slot in O(log n) comparisons (the shifting is still O(n) moves per element).
     */
    private static <T extends Comparable<? super T>> void binaryInsertionSort(List<T> a, int lo, int hi, int start) {
        for (int i = start; i < hi; i++) {
            T x = a.get(i);
            int left = lo;
            int right = i;
            while (left < right) { // upper bound: first position whose value is > x
                int mid = left + (right - left) / 2;
                if (x.compareTo(a.get(mid)) < 0) {
                    right = mid;
                } else {
                    left = mid + 1;
                }
            }
            for (int j = i; j > left; j--) {
                a.set(j, a.get(j - 1));
            }
            a.set(left, x);
        }
    }

    /** Restores the stack invariants after a push by merging adjacent runs. */
    private static <T extends Comparable<? super T>> void mergeCollapse(List<T> a, List<Run> runs) {
        while (runs.size() > 1) {
            int k = runs.size() - 2; // runs[k] is Y, runs[k + 1] is X (the top)
            boolean zTooShort = k > 0 && runs.get(k - 1).length() <= runs.get(k).length() + runs.get(k + 1).length();
            boolean wTooShort = k > 1 && runs.get(k - 2).length() <= runs.get(k - 1).length() + runs.get(k).length();
            if (zTooShort || wTooShort) {
                if (runs.get(k - 1).length() < runs.get(k + 1).length()) {
                    k--; // merge Y with Z (the smaller neighbour) instead of with X
                }
                mergeAt(a, runs, k);
            } else if (runs.get(k).length() <= runs.get(k + 1).length()) {
                mergeAt(a, runs, k);
            } else {
                break; // all invariants hold
            }
        }
    }

    /** Merges the adjacent runs {@code runs[i]} and {@code runs[i + 1]}; the left run wins ties. */
    private static <T extends Comparable<? super T>> void mergeAt(List<T> a, List<Run> runs, int i) {
        Run left = runs.get(i);
        Run right = runs.get(i + 1);
        int mid = right.start();
        int end = right.start() + right.length();
        // Only the left run needs a copy: the write position never overtakes the right-run reader.
        List<T> leftCopy = new ArrayList<>(a.subList(left.start(), mid));
        int l = 0;
        int r = mid;
        int k = left.start();
        while (l < leftCopy.size() && r < end) {
            if (a.get(r).compareTo(leftCopy.get(l)) < 0) { // strictly smaller: right goes first
                a.set(k++, a.get(r++));
            } else {
                a.set(k++, leftCopy.get(l++)); // ties take the left run: stable
            }
        }
        while (l < leftCopy.size()) {
            a.set(k++, leftCopy.get(l++));
        }
        // Anything left in the right run is already in place.
        runs.set(i, new Run(left.start(), left.length() + right.length()));
        runs.remove(i + 1);
    }
}
