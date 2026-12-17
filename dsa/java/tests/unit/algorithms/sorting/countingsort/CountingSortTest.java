package unit.algorithms.sorting.countingsort;

import algorithms.sorting.countingsort.CountingSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link CountingSort}. It sorts integer keys, so the generic {@code SortingContract}
 * checks (which also sort strings) are repeated here for integers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CountingSortTest {

    /** A record sorted by {@code key}; {@code tag} shows the original order. */
    private record Tagged(int key, String tag) {
    }

    @Test
    void sortsEdgeCases() {
        assertEquals(List.of(), CountingSort.countingSort(List.of()));
        assertEquals(List.of(7), CountingSort.countingSort(List.of(7)));
        assertEquals(List.of(1, 2, 3), CountingSort.countingSort(List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), CountingSort.countingSort(List.of(3, 2, 1)));
        assertEquals(List.of(4, 4, 4), CountingSort.countingSort(List.of(4, 4, 4)));
        assertEquals(List.of(-5, -1, 0, 3, 3), CountingSort.countingSort(List.of(3, -1, 0, 3, -5)));
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        Random random = new Random(42);
        for (int trial = 0; trial < 50; trial++) {
            List<Integer> input = random.ints(random.nextInt(80), -1_000, 1_000).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, CountingSort.countingSort(input), "input " + input);
        }
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        List<Integer> input = new ArrayList<>(List.of(5, 1, 4, 2, 3));
        CountingSort.countingSort(input);
        assertEquals(List.of(5, 1, 4, 2, 3), input);
    }

    @Test
    @DisplayName("countingSortByKey is stable and compares keys only")
    void byKeyIsStable() {
        List<Tagged> input = List.of(new Tagged(2, "d"), new Tagged(-1, "c"), new Tagged(2, "b"), new Tagged(-1, "a"));
        assertEquals(List.of("c", "a", "d", "b"), CountingSort.countingSortByKey(input, Tagged::key).stream().map(Tagged::tag).toList());
    }

    @Test
    @DisplayName("a key range too large for a count array is rejected")
    void rejectsHugeKeyRange() {
        assertThrows(IllegalArgumentException.class,
                () -> CountingSort.countingSort(List.of(Integer.MIN_VALUE, Integer.MAX_VALUE)));
    }

    @Test
    void sortsNegativeOnlyKeys() {
        assertEquals(List.of(-9, -7, -7, -1), CountingSort.countingSort(List.of(-7, -1, -9, -7)));
    }
}
