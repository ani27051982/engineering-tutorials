package algorithms.sorting.radixsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * LSD (least significant digit first) radix sort, base 10: a stable distribution by the ones
 * digit, then by the tens digit, and so on.
 *
 * <p>O(d * (n + 10)) time, where d is the number of decimal digits of {@code max - min}; O(n)
 * extra space; stable. No element comparisons at all. The methods return a <strong>new</strong>
 * list and never modify their input.
 *
 * @author Animesh Kumar Dubey
 */
public final class RadixSort {

    private static final int BASE = 10;

    private RadixSort() {
        // static helpers only
    }

    /**
     * Sorts integers ascending, negatives included. O(d * (n + 10)).
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @return a new ascending list
     */
    public static List<Integer> radixSort(List<Integer> input) {
        return radixSortByKey(input, Integer::intValue);
    }

    /**
     * Stable LSD radix sort of arbitrary elements by an integer key. O(d * (n + 10)).
     *
     * <p><b>Why it works:</b> after the pass for digit {@code i}, the elements are ordered by
     * their last {@code i + 1} digits. Each pass orders by its own digit, and because the pass is
     * stable, elements whose digit is equal stay in the order the earlier passes gave them.
     *
     * <p><b>Negative keys:</b> every key is shifted by the minimum ({@code key - min >= 0}) and
     * digits are taken from the shifted value. We move whole elements, not keys, so nothing has
     * to be shifted back. (Digits of negative numbers are a trap: {@code -45 % 10} is
     * {@code -5} in Java but {@code 5} in Python.) The shifted key can reach
     * {@code 2^32 - 1}, so it is a {@code long}.
     *
     * <p>Passes continue while {@code place <= max - min}; there is always at least one pass.
     *
     * @param input the elements to sort (not modified)
     * @param key   extracts the integer sort key; only keys are compared, never elements
     * @param <T>   element type
     * @return a new list ordered by ascending key, equal keys in input order
     */
    public static <T> List<T> radixSortByKey(List<T> input, ToIntFunction<? super T> key) {
        List<T> a = new ArrayList<>(input);
        if (a.isEmpty()) {
            return a;
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (T x : a) {
            long k = key.applyAsInt(x);
            min = Math.min(min, k);
            max = Math.max(max, k);
        }
        long span = max - min;
        long place = 1;
        while (true) {
            List<List<T>> buckets = new ArrayList<>(BASE);
            for (int d = 0; d < BASE; d++) {
                buckets.add(new ArrayList<>());
            }
            for (T x : a) { // input order within each bucket: this is the stable step
                long shifted = key.applyAsInt(x) - min;
                buckets.get((int) (shifted / place % BASE)).add(x);
            }
            a.clear();
            for (List<T> bucket : buckets) {
                a.addAll(bucket);
            }
            place *= BASE; // at most 10^10 here (span < 2^32): no overflow in a long
            if (place > span) {
                break; // every digit of the largest shifted key has been used
            }
        }
        return a;
    }

    /**
     * Demo of LSD radix sort: sorts integers (negatives included) one decimal digit at a time,
     * sorts words by length with the stable by-key variant, then an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.radixsort.RadixSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Radix sort ==");
        List<Integer> input = new ArrayList<>(List.of(170, 45, 75, -90, 802, 24, 2, 66));
        // Digits are taken from value - min, so negatives work; each pass must be stable, or the
        // order established by the lower digits would be lost.
        System.out.println("radixSort(" + input + ") -> " + radixSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        List<String> words = List.of("pear", "fig", "apple", "kiwi", "plum");
        System.out.println("radixSortByKey(" + words + ", length) -> " + radixSortByKey(words, String::length) + " (stable)");
        // Edge case: extreme values; the span max - min is computed in a long, so nothing overflows.
        System.out.println("radixSort([MAX_VALUE, 0, MIN_VALUE]) -> " + radixSort(List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE)));
        try {
            radixSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("radixSort([3, null, 1]) -> error: NullPointerException (null has no digits)");
        }
    }
}
