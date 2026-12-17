package unit.algorithms.greedy.fractionalknapsack;

import algorithms.greedy.fractionalknapsack.FractionalKnapsack;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link FractionalKnapsack}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FractionalKnapsackTest {

    private static final double EPS = 1e-9;

    @Test
    void classic() {
        assertEquals(240.0, FractionalKnapsack.fractionalKnapsack(new int[] {10, 20, 30}, new int[] {60, 100, 120}, 50), EPS);
    }

    @Test
    void fractionIsNotRoundedDown() {
        assertEquals(10.0 / 3, FractionalKnapsack.fractionalKnapsack(new int[] {3}, new int[] {10}, 1), EPS);
    }

    @Test
    void everythingFits() {
        assertEquals(15.0, FractionalKnapsack.fractionalKnapsack(new int[] {1, 2}, new int[] {5, 10}, 100), EPS);
    }

    @Test
    void ordersByRatioNotByValueOrWeight() {
        // ratios: 1, 5, 2 -> take item 1 fully (w 2, v 10) then 2 units of item 2 (v 4).
        assertEquals(14.0, FractionalKnapsack.fractionalKnapsack(new int[] {10, 2, 5}, new int[] {10, 10, 10}, 4), EPS);
    }

    @Test
    void emptyOrZeroCapacity() {
        assertEquals(0.0, FractionalKnapsack.fractionalKnapsack(new int[] {}, new int[] {}, 10), EPS);
        assertEquals(0.0, FractionalKnapsack.fractionalKnapsack(new int[] {1}, new int[] {9}, 0), EPS);
        assertEquals(0.0, FractionalKnapsack.fractionalKnapsack(new int[] {1}, new int[] {0}, 5), EPS);
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> FractionalKnapsack.fractionalKnapsack(new int[] {1, 2}, new int[] {1}, 3));
        assertThrows(IllegalArgumentException.class, () -> FractionalKnapsack.fractionalKnapsack(new int[] {1}, new int[] {1}, -1));
        assertThrows(IllegalArgumentException.class, () -> FractionalKnapsack.fractionalKnapsack(new int[] {0}, new int[] {5}, 3));
        assertThrows(IllegalArgumentException.class, () -> FractionalKnapsack.fractionalKnapsack(new int[] {1}, new int[] {-1}, 1));
    }
}
