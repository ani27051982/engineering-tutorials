package algorithms.dynamicprogramming;

import java.util.Arrays;

/**
 * Four classic dynamic-programming problems.
 *
 * <p>Dynamic programming applies when a problem has <em>overlapping subproblems</em> (the same
 * smaller question is asked many times) and <em>optimal substructure</em> (the best answer is
 * built from best answers to smaller questions). Store each subproblem's answer once and reuse
 * it. Two styles:
 * <ul>
 *   <li><b>Top-down (memoisation)</b>: write the natural recursion and cache results.</li>
 *   <li><b>Bottom-up (tabulation)</b>: fill a table from the smallest subproblems upward; no
 *       recursion, and often the table can shrink to a few variables.</li>
 * </ul>
 */
public final class DynamicProgramming {

    /** Largest n whose Fibonacci number fits in a {@code long}. */
    public static final int MAX_FIBONACCI_N = 92;

    private DynamicProgramming() {
        // static helpers only
    }

    /**
     * Fibonacci, top-down: the textbook recursion {@code F(n) = F(n-1) + F(n-2)} with a memo
     * table. Without the memo the call tree has ~1.6^n nodes; with it each F(k) is computed
     * once, so O(n) time and O(n) space (memo + call stack).
     *
     * @param n index, {@code 0 <= n <= 92}
     * @return F(n), with F(0) = 0 and F(1) = 1
     * @throws IllegalArgumentException if {@code n} is out of range
     */
    public static long fibonacciMemo(int n) {
        checkFibonacciArgument(n);
        long[] memo = new long[n + 1];
        Arrays.fill(memo, -1); // -1 = "not computed yet"; every real F(k) is >= 0
        return fibonacciMemo(n, memo);
    }

    private static long fibonacciMemo(int n, long[] memo) {
        if (n < 2) {
            return n;
        }
        if (memo[n] < 0) {
            memo[n] = fibonacciMemo(n - 1, memo) + fibonacciMemo(n - 2, memo);
        }
        return memo[n];
    }

    /**
     * Fibonacci, bottom-up: iterate from F(0), F(1) upward keeping only the last two values.
     * O(n) time, O(1) space, no recursion.
     *
     * @param n index, {@code 0 <= n <= 92}
     * @return F(n)
     * @throws IllegalArgumentException if {@code n} is out of range
     */
    public static long fibonacciBottomUp(int n) {
        checkFibonacciArgument(n);
        long previous = 0; // F(i)
        long current = 1;  // F(i + 1)
        for (int i = 0; i < n; i++) {
            long next = previous + current;
            previous = current;
            current = next;
        }
        return previous;
    }

    private static void checkFibonacciArgument(int n) {
        if (n < 0 || n > MAX_FIBONACCI_N) {
            throw new IllegalArgumentException("n must be in [0, " + MAX_FIBONACCI_N + "], got " + n);
        }
    }

    /**
     * Fewest coins summing to {@code amount}, with unlimited coins of each denomination.
     * {@code dp[x]} = fewest coins for amount x = 1 + min over coins c of {@code dp[x - c]}.
     * O(amount * coins) time, O(amount) space.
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
     * Length of the longest common subsequence (characters in order, not necessarily
     * adjacent). {@code dp[i][j]} = LCS of the first i chars of a and the first j chars of b.
     * O(|a| * |b|) time and space.
     *
     * @param a first string
     * @param b second string
     * @return the LCS length
     */
    public static int lcs(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1]; // row/column 0 = empty prefix
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                dp[i][j] = a.charAt(i - 1) == b.charAt(j - 1)
                        ? dp[i - 1][j - 1] + 1
                        : Math.max(dp[i - 1][j], dp[i][j - 1]);
            }
        }
        return dp[a.length()][b.length()];
    }

    /**
     * 0/1 knapsack: choose items (each at most once) with total weight {@code <= capacity}
     * maximising total value. O(n * capacity) time, O(capacity) space.
     *
     * <p>{@code dp[c]} = best value with capacity c using the items seen so far. The inner loop
     * runs capacity <em>downwards</em> so {@code dp[c - w]} still holds the value from before
     * this item was considered; running upwards would let one item be taken many times (that
     * is the unbounded knapsack).
     *
     * @param weights  item weights, {@code >= 0}
     * @param values   item values, same length as {@code weights}
     * @param capacity knapsack capacity, {@code >= 0}
     * @return the maximum total value
     * @throws IllegalArgumentException on mismatched lengths or negative inputs
     */
    public static int knapsack(int[] weights, int[] values, int capacity) {
        if (weights.length != values.length) {
            throw new IllegalArgumentException("weights and values must have the same length");
        }
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0, got " + capacity);
        }
        int[] dp = new int[capacity + 1];
        for (int item = 0; item < weights.length; item++) {
            int w = weights[item];
            if (w < 0) {
                throw new IllegalArgumentException("weights must be >= 0, got " + w);
            }
            for (int c = capacity; c >= w; c--) {
                dp[c] = Math.max(dp[c], dp[c - w] + values[item]);
            }
        }
        return dp[capacity];
    }
}
