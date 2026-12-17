package unit.algorithms.sorting.radixsort;

import algorithms.sorting.radixsort.RadixSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link RadixSort}. It sorts integer keys, so the generic {@code SortingContract}
 * checks (which also sort strings) are repeated here for integers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RadixSortTest {

    /** A record sorted by {@code key}; {@code tag} shows the original order. */
    private record Tagged(int key, String tag) {
    }

    @Test
    void sortsEdgeCases() {
        assertEquals(List.of(), RadixSort.radixSort(List.of()));
        assertEquals(List.of(7), RadixSort.radixSort(List.of(7)));
        assertEquals(List.of(1, 2, 3), RadixSort.radixSort(List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), RadixSort.radixSort(List.of(3, 2, 1)));
        assertEquals(List.of(4, 4, 4), RadixSort.radixSort(List.of(4, 4, 4)));
        assertEquals(List.of(-5, -1, 0, 3, 3), RadixSort.radixSort(List.of(3, -1, 0, 3, -5)));
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        Random random = new Random(42);
        for (int trial = 0; trial < 50; trial++) {
            List<Integer> input = random.ints(random.nextInt(80), -1_000, 1_000).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, RadixSort.radixSort(input), "input " + input);
        }
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        List<Integer> input = new ArrayList<>(List.of(5, 1, 4, 2, 3));
        RadixSort.radixSort(input);
        assertEquals(List.of(5, 1, 4, 2, 3), input);
    }

    @Test
    @DisplayName("radixSortByKey is stable and compares keys only")
    void byKeyIsStable() {
        List<Tagged> input = List.of(new Tagged(2, "d"), new Tagged(-1, "c"), new Tagged(2, "b"), new Tagged(-1, "a"));
        assertEquals(List.of("c", "a", "d", "b"), RadixSort.radixSortByKey(input, Tagged::key).stream().map(Tagged::tag).toList());
    }

    @Test
    @DisplayName("full int range: the shifted key needs 64 bits")
    void handlesFullIntRange() {
        List<Integer> input = List.of(Integer.MAX_VALUE, -45, Integer.MIN_VALUE, 45, 0, -1);
        assertEquals(List.of(Integer.MIN_VALUE, -45, -1, 0, 45, Integer.MAX_VALUE), RadixSort.radixSort(input));
    }

    @Test
    @DisplayName("multi-digit keys need several passes; a single distinct key needs one")
    void multiDigitAndSingleKey() {
        assertEquals(List.of(2, 24, 45, 66, 75, 90, 170, 802), RadixSort.radixSort(List.of(170, 45, 75, 90, 802, 24, 2, 66)));
        assertEquals(List.of(-3, -3), RadixSort.radixSort(List.of(-3, -3)));
    }
}
