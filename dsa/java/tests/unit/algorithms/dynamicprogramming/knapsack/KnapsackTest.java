package unit.algorithms.dynamicprogramming.knapsack;

import algorithms.dynamicprogramming.knapsack.Knapsack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Knapsack}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KnapsackTest {

    @Test
    void knapsack() {
        assertEquals(9, Knapsack.knapsack(new int[] {1, 3, 4, 5}, new int[] {1, 4, 5, 7}, 7));
        assertEquals(220, Knapsack.knapsack(new int[] {10, 20, 30}, new int[] {60, 100, 120}, 50));
        assertEquals(0, Knapsack.knapsack(new int[] {}, new int[] {}, 10));
    }

    @Test
    @DisplayName("0/1 knapsack never takes the same item twice")
    void knapsackUsesEachItemOnce() {
        // Unbounded knapsack would answer 50 (five copies of the item).
        assertEquals(10, Knapsack.knapsack(new int[] {1}, new int[] {10}, 5));
    }

    @Test
    void knapsackRejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> Knapsack.knapsack(new int[] {1, 2}, new int[] {1}, 5));
        assertThrows(IllegalArgumentException.class, () -> Knapsack.knapsack(new int[] {1}, new int[] {1}, -1));
        assertThrows(IllegalArgumentException.class, () -> Knapsack.knapsack(new int[] {-1}, new int[] {1}, 3));
    }

    @Test
    @DisplayName("a total above the int limit is exact, not wrapped")
    void totalAboveIntLimit() {
        // Each value fits in an int, their sum (4 * 10^9) does not. An int table wraps the sum to a
        // negative number and then reports 2 * 10^9, the value of one item alone.
        assertEquals(4_000_000_000L,
                Knapsack.knapsack(new int[] {1, 1}, new int[] {2_000_000_000, 2_000_000_000}, 2));
        assertEquals(3L * Integer.MAX_VALUE, Knapsack.knapsack(new int[] {1, 2, 3},
                new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, 6));
    }
}
