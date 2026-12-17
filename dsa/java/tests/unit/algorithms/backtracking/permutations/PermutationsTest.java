package unit.algorithms.backtracking.permutations;

import algorithms.backtracking.permutations.Permutations;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link Permutations}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PermutationsTest {

    @Test
    void emptyAndSingle() {
        assertEquals(List.of(List.of()), Permutations.permutations(new int[] {}));
        assertEquals(List.of(List.of(7)), Permutations.permutations(new int[] {7}));
    }

    @Test
    void indexOrder() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(1, 3, 2), List.of(2, 1, 3), List.of(2, 3, 1),
                List.of(3, 1, 2), List.of(3, 2, 1)), Permutations.permutations(new int[] {1, 2, 3}));
        assertEquals(List.of(List.of(3, 1, 2), List.of(3, 2, 1), List.of(1, 3, 2), List.of(1, 2, 3),
                List.of(2, 3, 1), List.of(2, 1, 3)), Permutations.permutations(new int[] {3, 1, 2}));
    }

    @Test
    void duplicatesAreNotMerged() {
        List<List<Integer>> perms = Permutations.permutations(new int[] {1, 1, 2});
        assertEquals(6, perms.size());
        assertEquals(3, new HashSet<>(perms).size());
    }

    @Test
    void countIsFactorialAndInputUntouched() {
        int[] items = {4, 3, 2, 1, 0};
        assertEquals(120, Permutations.permutations(items).size());
        assertArrayEquals(new int[] {4, 3, 2, 1, 0}, items);
    }
}
