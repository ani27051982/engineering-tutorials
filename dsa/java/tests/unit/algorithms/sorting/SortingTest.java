package unit.algorithms.sorting;

import algorithms.sorting.Sorting;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Unit tests for every algorithm in {@link Sorting}, run with the same inputs. */
@Tag("unit")
class SortingTest {

    /** Each sort under test, with a readable name for the test report. */
    static Stream<Arguments> sorts() {
        return Stream.of(
                Arguments.of("insertionSort", (UnaryOperator<List<Integer>>) Sorting::insertionSort),
                Arguments.of("mergeSort", (UnaryOperator<List<Integer>>) Sorting::mergeSort),
                Arguments.of("quickSort", (UnaryOperator<List<Integer>>) Sorting::quickSort),
                Arguments.of("heapSort", (UnaryOperator<List<Integer>>) Sorting::heapSort));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sorts")
    void sortsEdgeCases(String name, UnaryOperator<List<Integer>> sort) {
        assertEquals(List.of(), sort.apply(List.of()));
        assertEquals(List.of(7), sort.apply(List.of(7)));
        assertEquals(List.of(1, 2, 3), sort.apply(List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), sort.apply(List.of(3, 2, 1)));
        assertEquals(List.of(4, 4, 4), sort.apply(List.of(4, 4, 4)));
        assertEquals(List.of(-5, -1, 0, 3, 3), sort.apply(List.of(3, -1, 0, 3, -5)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sorts")
    void matchesCollectionsSortOnRandomInput(String name, UnaryOperator<List<Integer>> sort) {
        Random random = new Random(42);
        for (int trial = 0; trial < 50; trial++) {
            List<Integer> input = new ArrayList<>();
            int n = random.nextInt(60);
            for (int i = 0; i < n; i++) {
                input.add(random.nextInt(21) - 10); // small range => many duplicates
            }
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, sort.apply(input), "input " + input);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sorts")
    @DisplayName("the input list is never modified")
    void doesNotMutateInput(String name, UnaryOperator<List<Integer>> sort) {
        List<Integer> input = new ArrayList<>(List.of(5, 1, 4, 2, 3));
        sort.apply(input);
        assertEquals(List.of(5, 1, 4, 2, 3), input);
    }

    @Test
    @DisplayName("insertion and merge sort are stable")
    void stableSortsKeepEqualKeysInOrder() {
        // Records compare by key only; the label shows the original order.
        record Item(int key, String label) implements Comparable<Item> {
            @Override
            public int compareTo(Item other) {
                return Integer.compare(key, other.key);
            }
        }
        List<Item> input = List.of(new Item(2, "a"), new Item(1, "b"), new Item(2, "c"), new Item(1, "d"));
        List<String> expected = List.of("b", "d", "a", "c");
        assertEquals(expected, Sorting.mergeSort(input).stream().map(Item::label).toList());
        assertEquals(expected, Sorting.insertionSort(input).stream().map(Item::label).toList());
    }

    @Test
    void sortsStrings() {
        assertEquals(List.of("apple", "kiwi", "pear"), Sorting.quickSort(List.of("pear", "apple", "kiwi")));
    }
}
