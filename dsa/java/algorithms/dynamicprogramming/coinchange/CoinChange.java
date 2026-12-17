package algorithms.dynamicprogramming.coinchange;

import java.util.Arrays;

/**
 * Coin change (minimum coins): the fewest coins that sum to an amount, with unlimited coins of
 * each denomination. O(amount * coins) time, O(amount) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class CoinChange {

    private CoinChange() {
        // static helpers only
    }

    /**
     * Fewest coins summing to {@code amount}. {@code dp[x]} = fewest coins for amount x
     * = 1 + min over coins c of {@code dp[x - c]}. O(amount * coins) time, O(amount) space.
     *
     * <p>Greedy ("take the biggest coin first") is wrong in general: for coins {1, 3, 4} and
     * amount 6 greedy gives 4+1+1 (3 coins) but 3+3 needs only 2.
     *
     * @param coins  positive denominations
     * @param amount target, {@code >= 0}
     * @return the minimum number of coins, or -1 if the amount cannot be made
     * @throws IllegalArgumentException if {@code amount < 0} or a coin is not positive
     */
    public static int coinChange(int[] coins, int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0, got " + amount);
        }
        for (int c : coins) {
            if (c <= 0) {
                throw new IllegalArgumentException("coins must be positive, got " + c);
            }
        }
        // amount + 1 works as "infinity": no answer can use more than amount coins (all 1s).
        int impossible = amount + 1;
        int[] dp = new int[amount + 1];
        Arrays.fill(dp, impossible);
        dp[0] = 0;
        for (int x = 1; x <= amount; x++) {
            for (int c : coins) {
                if (c <= x) {
                    dp[x] = Math.min(dp[x], dp[x - c] + 1);
                }
            }
        }
        return dp[amount] > amount ? -1 : dp[amount];
    }
}
