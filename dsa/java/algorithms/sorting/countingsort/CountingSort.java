package algorithms.sorting.countingsort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Counting sort: sorts by small integer keys without comparing elements, by counting how many
 * times each key occurs.
 *
 * <p>O(n + k) time and O(n + k) extra space, where {@code k = max - min + 1} is the key range;
 * stable. Only sensible when {@code k} is not much larger than {@code n}. The methods return a
 * <strong>new</strong> list and never modify their input.
 *
 * @author Animesh Kumar Dubey
 */
public final class CountingSort {

    /** Largest key range we allocate a count array for (Java arrays hold at most ~2^31 slots). */
    private static final long MAX_RANGE = Integer.MAX_VALUE - 8;

    private CountingSort() {
        // static helpers only
    }

    /**
     * Sorts integers ascending. Negative values work (keys are offset by the minimum).
     * O(n + k), k = max - min + 1.
     *
     * @param input the values to sort (not modified); elements must be non-null
     * @return a new ascending list
     * @throws IllegalArgumentException if {@code max - min + 1} is too large to allocate counts for
     */
    public static List<Integer> countingSort(List<Integer> input) {
        return countingSortByKey(input, Integer::intValue);
    }

    /**
     * Stable counting sort of arbitrary elements by an integer key. O(n + k), k = key range.
     *
     * <ol>
     *   <li>{@code counts[key - min]} = how often each key occurs.</li>
     *   <li>Prefix sums turn counts into "one past the last slot" of each key in the output.</li>
     *   <li>Walk the input <strong>right to left</strong>, decrementing the end position of the
     *       element's key and placing it there. The last element with a given key takes the last
     *       slot of that key, so equal keys keep their input order (stable). Walking left to
     *       right with end positions would reverse them.</li>
     * </ol>
     * Stability is what lets radix sort use counting sort one digit at a time.
     *
     * @param input the elements to sort (not modified)
     * @param key   extracts the integer sort key; only keys are compared, never elements
     * @param <T>   element type
     * @return a new list ordered by ascending key, equal keys in input order
     * @throws IllegalArgumentException if the key range is too large to allocate counts for
     */
    public static <T> List<T> countingSortByKey(List<T> input, ToIntFunction<? super T> key) {
        int n = input.size();
        if (n == 0) {
            return new ArrayList<>();
        }
        int[] keys = new int[n];
        for (int i = 0; i < n; i++) {
            keys[i] = key.applyAsInt(input.get(i));
        }
        int min = Arrays.stream(keys).min().getAsInt();
        int max = Arrays.stream(keys).max().getAsInt();
        long range = (long) max - min + 1; // long: max - min overflows int for keys of opposite sign
        if (range > MAX_RANGE) {
            throw new IllegalArgumentException("key range " + range + " is too large for counting sort");
        }
        int[] counts = new int[(int) range];
        for (int k : keys) {
            counts[k - min]++;
        }
        for (int i = 1; i < counts.length; i++) {
            counts[i] += counts[i - 1]; // counts[i] = one past the last slot for key min + i
        }
        List<T> out = new ArrayList<>(input); // right size; every slot is overwritten below
        for (int i = n - 1; i >= 0; i--) {
            out.set(--counts[keys[i] - min], input.get(i));
        }
        return out;
    }

    /**
     * Demo of counting sort: sorts small integers (negatives included) without a single
     * comparison, sorts words by length with the stable by-key variant, then an edge case and a
     * caught error for a key range too large to count.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.sorting.countingsort.CountingSort}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Counting sort ==");
        List<Integer> input = new ArrayList<>(List.of(4, -1, 3, 4, 0, -1, 2));
        // Counts are indexed by value - min, so negative values need no special case.
        System.out.println("countingSort(" + input + ") -> " + countingSort(input));
        System.out.println("input afterwards -> " + input + " (a new list is returned)");
        // Stable: words of equal length keep their input order (pear before kiwi before plum).
        List<String> words = List.of("pear", "fig", "apple", "kiwi", "plum");
        System.out.println("countingSortByKey(" + words + ", length) -> " + countingSortByKey(words, String::length));
        // Edge case: a single repeated key is a range of one.
        System.out.println("countingSort([7, 7, 7]) -> " + countingSort(List.of(7, 7, 7)) + ", countingSort([]) -> " + countingSort(List.of()));
        try {
            // Two values, but max - min + 1 is about 2^32: an array of counts that big cannot exist.
            countingSort(List.of(Integer.MIN_VALUE, Integer.MAX_VALUE));
        } catch (IllegalArgumentException e) {
            System.out.println("countingSort([MIN_VALUE, MAX_VALUE]) -> error: " + e.getMessage());
        }
    }
}
