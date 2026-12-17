package unit.algorithms.dynamicprogramming.coinchange;

import algorithms.dynamicprogramming.coinchange.CoinChange;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link CoinChange}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoinChangeTest {

    @Test
    void coinChange() {
        assertEquals(3, CoinChange.coinChange(new int[] {1, 2, 5}, 11));
        assertEquals(-1, CoinChange.coinChange(new int[] {2}, 3));
        assertEquals(0, CoinChange.coinChange(new int[] {1}, 0));
        assertEquals(-1, CoinChange.coinChange(new int[] {}, 5));
    }

    @Test
    @DisplayName("coin change beats the greedy choice")
    void coinChangeIsNotGreedy() {
        assertEquals(2, CoinChange.coinChange(new int[] {1, 3, 4}, 6)); // 3+3, greedy says 4+1+1
    }

    @Test
    void coinChangeRejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> CoinChange.coinChange(new int[] {1}, -1));
        assertThrows(IllegalArgumentException.class, () -> CoinChange.coinChange(new int[] {0, 1}, 3));
    }
}
