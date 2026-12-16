package unit.algorithms.dynamicprogramming;

import algorithms.dynamicprogramming.DynamicProgramming;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Unit tests for {@link DynamicProgramming}. */
@Tag("unit")
class DynamicProgrammingTest {

    @Test
    void fibonacciSmallValues() {
        long[] expected = {0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55};
        for (int n = 0; n < expected.length; n++) {
            assertEquals(expected[n], DynamicProgramming.fibonacciMemo(n));
            assertEquals(expected[n], DynamicProgramming.fibonacciBottomUp(n));
        }
    }

    @Test
    @DisplayName("memoised and bottom-up Fibonacci agree up to the long limit")
    void fibonacciVariantsAgree() {
        for (int n = 0; n <= DynamicProgramming.MAX_FIBONACCI_N; n++) {
            assertEquals(DynamicProgramming.fibonacciBottomUp(n), DynamicProgramming.fibonacciMemo(n));
        }
        assertEquals(7_540_113_804_746_346_429L, DynamicProgramming.fibonacciBottomUp(92));
    }

    @Test
    void fibonacciRejectsOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> DynamicProgramming.fibonacciMemo(-1));
        assertThrows(IllegalArgumentException.class, () -> DynamicProgramming.fibonacciBottomUp(93));
    }

    @Test
    void coinChange() {
        assertEquals(3, DynamicProgramming.coinChange(new int[] {1, 2, 5}, 11));
        assertEquals(-1, DynamicProgramming.coinChange(new int[] {2}, 3));
        assertEquals(0, DynamicProgramming.coinChange(new int[] {1}, 0));
        assertEquals(-1, DynamicProgramming.coinChange(new int[] {}, 5));
    }

    @Test
    @DisplayName("coin change beats the greedy choice")
    void coinChangeIsNotGreedy() {
        assertEquals(2, DynamicProgramming.coinChange(new int[] {1, 3, 4}, 6)); // 3+3, greedy says 4+1+1
    }

    @Test
    void coinChangeRejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> DynamicProgramming.coinChange(new int[] {1}, -1));
        assertThrows(IllegalArgumentException.class, () -> DynamicProgramming.coinChange(new int[] {0, 1}, 3));
    }

    @Test
    void longestCommonSubsequence() {
        assertEquals(3, DynamicProgramming.lcs("abcde", "ace"));
        assertEquals(0, DynamicProgramming.lcs("abc", "def"));
        assertEquals(0, DynamicProgramming.lcs("", "abc"));
        assertEquals(4, DynamicProgramming.lcs("AGGTAB", "GXTXAYB"));
    }

    @Test
    void knapsack() {
        assertEquals(9, DynamicProgramming.knapsack(new int[] {1, 3, 4, 5}, new int[] {1, 4, 5, 7}, 7));
        assertEquals(220, DynamicProgramming.knapsack(new int[] {10, 20, 30}, new int[] {60, 100, 120}, 50));
        assertEquals(0, DynamicProgramming.knapsack(new int[] {}, new int[] {}, 10));
    }

    @Test
    @DisplayName("0/1 knapsack never takes the same item twice")
    void knapsackUsesEachItemOnce() {
        // Unbounded knapsack would answer 50 (five copies of the item).
        assertEquals(10, DynamicProgramming.knapsack(new int[] {1}, new int[] {10}, 5));
    }

    @Test
    void knapsackRejectsBadInput() {
        assertThrows(IllegalArgumentException.class,
                () -> DynamicProgramming.knapsack(new int[] {1, 2}, new int[] {1}, 5));
        assertThrows(IllegalArgumentException.class,
                () -> DynamicProgramming.knapsack(new int[] {1}, new int[] {1}, -1));
    }
}
