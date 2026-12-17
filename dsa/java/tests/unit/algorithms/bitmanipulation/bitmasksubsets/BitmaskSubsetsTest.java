package unit.algorithms.bitmanipulation.bitmasksubsets;

import algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link BitmaskSubsets}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BitmaskSubsetsTest {

    @Test
    void emptyAndThree() {
        assertEquals(List.of(List.of()), BitmaskSubsets.bitmaskSubsets(new int[] {}));
        assertEquals(List.of(List.of(), List.of(1), List.of(2), List.of(1, 2), List.of(3), List.of(1, 3),
                List.of(2, 3), List.of(1, 2, 3)), BitmaskSubsets.bitmaskSubsets(new int[] {1, 2, 3}));
    }

    @Test
    void duplicatesAreKept() {
        assertEquals(List.of(List.of(), List.of(5), List.of(5), List.of(5, 5)), BitmaskSubsets.bitmaskSubsets(new int[] {5, 5}));
    }

    @Test
    void sizeAndFullSetLast() {
        List<List<Integer>> all = BitmaskSubsets.bitmaskSubsets(new int[12]);
        assertEquals(1 << 12, all.size());
        assertEquals(12, all.get(all.size() - 1).size()); // mask 2^n - 1 is included
    }

    @Test
    void rejectsMoreThanTwentyItems() {
        assertThrows(IllegalArgumentException.class, () -> BitmaskSubsets.bitmaskSubsets(new int[BitmaskSubsets.MAX_ITEMS + 1]));
    }
}
