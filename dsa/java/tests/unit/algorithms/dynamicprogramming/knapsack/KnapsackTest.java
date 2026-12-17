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
}
