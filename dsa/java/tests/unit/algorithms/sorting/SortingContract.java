package unit.algorithms.sorting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Shared assertions for the sorting contract: "return a new ascending list and never modify the
 * input". Every sorting lesson's unit test calls these with its own sort, so the same inputs are
 * used for every algorithm. Not a test class itself (no {@code @Test} methods).
 *
 * <p>Usage: {@code SortingContract.assertHandlesEdgeCases(MergeSort::mergeSort);}
 *
 * @author Animesh Kumar Dubey
 */
public final class SortingContract {

    /**
     * A generic sort function. A method reference such as {@code MergeSort::mergeSort} implements
     * it (a lambda cannot, because the method is generic).
     */
    @FunctionalInterface
    public interface Sort {
        /**
         * Sorts ascending.
         *
         * @param input values to sort (must not be modified)
         * @param <T>   element type
         * @return a new ascending list
         */
        <T extends Comparable<? super T>> List<T> sort(List<T> input);
    }

    /** Records compare by key only; the label shows the original order (for stability checks). */
    private record Item(int key, String label) implements Comparable<Item> {
        @Override
        public int compareTo(Item other) {
            return Integer.compare(key, other.key);
        }
    }

    private SortingContract() {
    }

    /**
     * Empty, single, sorted, reversed, all-equal and mixed-sign inputs.
     *
     * @param sort the sort under test
     */
    public static void assertHandlesEdgeCases(Sort sort) {
        assertEquals(List.of(), sort.sort(List.<Integer>of()));
        assertEquals(List.of(7), sort.sort(List.of(7)));
        assertEquals(List.of(1, 2, 3), sort.sort(List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), sort.sort(List.of(3, 2, 1)));
        assertEquals(List.of(4, 4, 4), sort.sort(List.of(4, 4, 4)));
        assertEquals(List.of(-5, -1, 0, 3, 3), sort.sort(List.of(3, -1, 0, 3, -5)));
    }

    /**
     * 50 seeded random lists with many duplicates must match {@link Collections#sort}.
     *
     * @param sort the sort under test
     */
    public static void assertMatchesCollectionsSortOnRandomInput(Sort sort) {
        Random random = new Random(42);
        for (int trial = 0; trial < 50; trial++) {
            List<Integer> input = new ArrayList<>();
            int n = random.nextInt(60);
            for (int i = 0; i < n; i++) {
                input.add(random.nextInt(21) - 10); // small range => many duplicates
            }
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, sort.sort(input), "input " + input);
        }
    }

    /**
     * The caller's list must be unchanged after sorting.
     *
     * @param sort the sort under test
     */
    public static void assertDoesNotMutateInput(Sort sort) {
        List<Integer> input = new ArrayList<>(List.of(5, 1, 4, 2, 3));
        sort.sort(input);
        assertEquals(List.of(5, 1, 4, 2, 3), input);
    }

    /**
     * Equal keys must keep their original relative order. Only call this for stable sorts.
     *
     * @param sort the sort under test
     */
    public static void assertStable(Sort sort) {
        List<Item> input = List.of(new Item(2, "a"), new Item(1, "b"), new Item(2, "c"), new Item(1, "d"));
        assertEquals(List.of("b", "d", "a", "c"), sort.sort(input).stream().map(Item::label).toList());
    }

    /**
     * The sort is generic: any {@link Comparable} works, not only integers.
     *
     * @param sort the sort under test
     */
    public static void assertSortsStrings(Sort sort) {
        assertEquals(List.of("apple", "kiwi", "pear"), sort.sort(List.of("pear", "apple", "kiwi")));
    }
}
