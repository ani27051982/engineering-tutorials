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

    /**
     * Demo of coin change (fewest coins): a case where greedy "largest coin first" fails, an
     * amount that cannot be made, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.coinchange.CoinChange}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Coin change ==");
        int[] coins = {1, 2, 5};
        System.out.println("coinChange(" + Arrays.toString(coins) + ", 11) -> " + coinChange(coins, 11) + " (5 + 5 + 1)");
        // Greedy takes 4 + 1 + 1 (3 coins); the DP tries every last coin and finds 3 + 3.
        int[] tricky = {1, 3, 4};
        System.out.println("coinChange(" + Arrays.toString(tricky) + ", 6) -> " + coinChange(tricky, 6) + " (3 + 3, greedy would use 3 coins)");
        System.out.println("coinChange([2], 3) -> " + coinChange(new int[] {2}, 3) + " (cannot be made)");
        // Edge case: amount 0 needs no coins.
        System.out.println("coinChange(" + Arrays.toString(coins) + ", 0) -> " + coinChange(coins, 0));
        try {
            coinChange(new int[] {0, 1}, 5);
        } catch (IllegalArgumentException e) {
            System.out.println("coinChange([0, 1], 5) -> error: " + e.getMessage());
        }
    }
}
