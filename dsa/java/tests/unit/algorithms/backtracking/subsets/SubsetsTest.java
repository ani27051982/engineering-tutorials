package unit.algorithms.backtracking.subsets;

import algorithms.backtracking.subsets.Subsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link Subsets}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SubsetsTest {

    @Test
    void emptyAndSingle() {
        assertEquals(List.of(List.of()), Subsets.subsets(new int[] {}));
        assertEquals(List.of(List.of(), List.of(9)), Subsets.subsets(new int[] {9}));
    }

    @Test
    void preOrder() {
        assertEquals(List.of(List.of(), List.of(1), List.of(1, 2), List.of(1, 2, 3), List.of(1, 3),
                List.of(2), List.of(2, 3), List.of(3)), Subsets.subsets(new int[] {1, 2, 3}));
    }

    @Test
    void keepsInputOrderAndDuplicates() {
        assertEquals(List.of(List.of(), List.of(2), List.of(2, 2), List.of(2)), Subsets.subsets(new int[] {2, 2}));
        assertEquals(List.of(List.of(), List.of(3), List.of(3, 1), List.of(1)), Subsets.subsets(new int[] {3, 1}));
    }

    @Test
    void countIsPowerOfTwo() {
        assertEquals(1 << 10, Subsets.subsets(new int[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}).size());
    }
}
