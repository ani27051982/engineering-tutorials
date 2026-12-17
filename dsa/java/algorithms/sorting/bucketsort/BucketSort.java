package algorithms.sorting.bucketsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Bucket sort for integer keys: scatter the elements into {@code n} equal-width buckets over
 * {@code [min, max]}, sort each bucket with insertion sort, and concatenate.
 *
 * <p>O(n) expected time when keys are spread evenly (each bucket then holds O(1) elements),
 * O(n^2) worst case (everything in one bucket); O(n) extra space; stable as implemented here.
 * The methods return a <strong>new</strong> list and never modify their input.
 *
 * @author Animesh Kumar Dubey
 */
public final class BucketSort {

    private BucketSort() {
        // static helpers only
    }

    /**
     * Sorts integers ascending, negatives included.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @return a new ascending list
     */
    public static List<Integer> bucketSort(List<Integer> input) {
        return bucketSortByKey(input, Integer::intValue);
    }

    /**
     * Bucket sort of arbitrary elements by an integer key.
     *
     * <p>The bucket of {@code x} is {@code (key(x) - min) * n / (max - min + 1)} (integer
     * division), which is always in {@code [0, n - 1]}: the numerator is at most
     * {@code (max - min) * n}, strictly less than {@code (max - min + 1) * n}. Dividing by
     * {@code max - min} instead would send the maximum to bucket {@code n} and crash. The
     * product reaches about {@code 2^32 * n}, so it is computed in {@code long}.
     *
     * <p>Buckets cover increasing key ranges, so concatenating sorted buckets gives a sorted
     * list. Elements enter their bucket in input order and insertion sort is stable, so equal
     * keys keep their input order.
     *
     * @param input the elements to sort (not modified)
     * @param key   extracts the integer sort key; only keys are compared, never elements
     * @param <T>   element type
     * @return a new list ordered by ascending key, equal keys in input order
     */
    public static <T> List<T> bucketSortByKey(List<T> input, ToIntFunction<? super T> key) {
        int n = input.size();
        if (n == 0) {
            return new ArrayList<>();
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (T x : input) {
            long k = key.applyAsInt(x);
            min = Math.min(min, k);
            max = Math.max(max, k);
        }
        long width = max - min + 1;
        List<List<T>> buckets = new ArrayList<>(n);
        for (int b = 0; b < n; b++) {
            buckets.add(new ArrayList<>());
        }
        for (T x : input) {
            int b = (int) ((key.applyAsInt(x) - min) * n / width);
            buckets.get(b).add(x);
        }
        List<T> out = new ArrayList<>(n);
        for (List<T> bucket : buckets) {
            insertionSortByKey(bucket, key);
            out.addAll(bucket);
        }
        return out;
    }

    /** In-place stable insertion sort of one (usually tiny) bucket; shifts while strictly greater. */
    private static <T> void insertionSortByKey(List<T> bucket, ToIntFunction<? super T> key) {
        for (int i = 1; i < bucket.size(); i++) {
            T current = bucket.get(i);
            int currentKey = key.applyAsInt(current);
            int j = i - 1;
            while (j >= 0 && key.applyAsInt(bucket.get(j)) > currentKey) {
                bucket.set(j + 1, bucket.get(j));
                j--;
            }
            bucket.set(j + 1, current);
        }
    }

    /**
     * Demo of bucket sort: scatters evenly spread integers into equal-width buckets, sorts words
     * by length with the stable by-key variant, then an edge case (every key in one bucket) and a
     * caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.bucketsort.BucketSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Bucket sort ==");
        List<Integer> input = new ArrayList<>(List.of(42, 7, 93, 18, 65, 31, 80, 54));
        // Spread evenly over [7, 93], so most of the 8 buckets get one value: close to O(n).
        System.out.println("bucketSort(" + input + ") -> " + bucketSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        List<String> words = List.of("pear", "fig", "apple", "kiwi", "plum");
        System.out.println("bucketSortByKey(" + words + ", length) -> " + bucketSortByKey(words, String::length) + " (stable)");
        // Edge case: when all keys are equal, everything lands in one bucket (the O(n^2) worst case
        // in general, harmless here because insertion sort on equal keys does no shifting).
        System.out.println("bucketSort([5, 5, 5, 5]) -> " + bucketSort(List.of(5, 5, 5, 5)) + ", bucketSort([]) -> " + bucketSort(List.of()));
        try {
            bucketSort(Arrays.asList(3, null, 1));
        } catch (NullPointerException e) {
            System.out.println("bucketSort([3, null, 1]) -> error: NullPointerException (null has no key)");
        }
    }
}
