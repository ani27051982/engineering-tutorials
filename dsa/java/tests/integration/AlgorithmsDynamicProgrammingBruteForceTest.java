package integration;

import algorithms.dynamicprogramming.coinchange.CoinChange;
import algorithms.dynamicprogramming.fibonacci.Fibonacci;
import algorithms.dynamicprogramming.knapsack.Knapsack;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cross-checks the DP answers against exhaustive search on small, seeded random inputs. Brute
 * force is exponential but obviously correct, which makes it a good oracle.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsDynamicProgrammingBruteForceTest {

    /** Tries every count of the first coin, then recurses on the rest. */
    private static int bruteCoins(int[] coins, int index, int amount) {
        if (amount == 0) {
            return 0;
        }
        if (index == coins.length) {
            return Integer.MAX_VALUE;
        }
        int best = Integer.MAX_VALUE;
        for (int count = 0; count * coins[index] <= amount; count++) {
            int rest = bruteCoins(coins, index + 1, amount - count * coins[index]);
            if (rest != Integer.MAX_VALUE) {
                best = Math.min(best, rest + count);
            }
        }
        return best;
    }

    /** Enumerates all 2^n subsets with a bit mask. */
    private static int bruteKnapsack(int[] weights, int[] values, int capacity) {
        int best = 0;
        for (int mask = 0; mask < (1 << weights.length); mask++) {
            int weight = 0;
            int value = 0;
            for (int i = 0; i < weights.length; i++) {
                if ((mask & (1 << i)) != 0) {
                    weight += weights[i];
                    value += values[i];
                }
            }
            if (weight <= capacity) {
                best = Math.max(best, value);
            }
        }
        return best;
    }

    @Test
    @DisplayName("coin change matches brute force")
    void coinChangeMatchesBruteForce() {
        Random random = new Random(2024);
        for (int trial = 0; trial < 200; trial++) {
            int[] coins = random.ints(1 + random.nextInt(4), 1, 12).toArray();
            int amount = random.nextInt(40);
            int brute = bruteCoins(coins, 0, amount);
            int expected = brute == Integer.MAX_VALUE ? -1 : brute;
            assertEquals(expected, CoinChange.coinChange(coins, amount),
                    () -> java.util.Arrays.toString(coins) + " amount " + amount);
        }
    }

    @Test
    @DisplayName("0/1 knapsack matches brute force")
    void knapsackMatchesBruteForce() {
        Random random = new Random(2025);
        for (int trial = 0; trial < 200; trial++) {
            int n = random.nextInt(9);
            int[] weights = random.ints(n, 1, 15).toArray();
            int[] values = random.ints(n, 0, 50).toArray();
            int capacity = random.nextInt(40);
            assertEquals(bruteKnapsack(weights, values, capacity),
                    Knapsack.knapsack(weights, values, capacity));
        }
    }

    @Test
    @DisplayName("memoised and bottom-up Fibonacci agree with the naive recursion")
    void fibonacciMatchesNaiveRecursion() {
        for (int n = 0; n <= 25; n++) {
            long naive = naiveFibonacci(n);
            assertEquals(naive, Fibonacci.fibonacciMemo(n));
            assertEquals(naive, Fibonacci.fibonacciBottomUp(n));
        }
    }

    private static long naiveFibonacci(int n) {
        return n < 2 ? n : naiveFibonacci(n - 1) + naiveFibonacci(n - 2);
    }
}
