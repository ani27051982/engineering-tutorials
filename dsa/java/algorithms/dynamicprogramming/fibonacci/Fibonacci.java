package algorithms.dynamicprogramming.fibonacci;

import java.util.Arrays;

/**
 * Fibonacci numbers two ways, the "hello world" of dynamic programming.
 *
 * <p>The naive recursion {@code F(n) = F(n-1) + F(n-2)} recomputes the same values over and over
 * (about 1.6^n calls). Dynamic programming stores each F(k) once:
 * <ul>
 *   <li><b>Top-down (memoisation)</b>: {@link #fibonacciMemo}, the recursion plus a cache.</li>
 *   <li><b>Bottom-up (tabulation)</b>: {@link #fibonacciBottomUp}, a loop from F(0) upward that
 *       keeps only the last two values.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Fibonacci {

    /** Largest n whose Fibonacci number fits in a {@code long}. */
    public static final int MAX_FIBONACCI_N = 92;

    private Fibonacci() {
        // static helpers only
    }

    /**
     * Fibonacci, top-down: the textbook recursion with a memo table. Each F(k) is computed once,
     * so O(n) time and O(n) space (memo + call stack).
     *
     * @param n index, {@code 0 <= n <= 92}
     * @return F(n), with F(0) = 0 and F(1) = 1
     * @throws IllegalArgumentException if {@code n} is out of range
     */
    public static long fibonacciMemo(int n) {
        checkArgument(n);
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
        checkArgument(n);
        long previous = 0; // F(i)
        long current = 1;  // F(i + 1)
        for (int i = 0; i < n; i++) {
            long next = previous + current;
            previous = current;
            current = next;
        }
        return previous;
    }

    private static void checkArgument(int n) {
        if (n < 0 || n > MAX_FIBONACCI_N) {
            throw new IllegalArgumentException("n must be in [0, " + MAX_FIBONACCI_N + "], got " + n);
        }
    }

    /**
     * Demo of the two dynamic-programming styles: top-down memoisation and bottom-up tabulation
     * agree on F(n), including the largest n that fits in a {@code long}. Ends with an edge case
     * and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.fibonacci.Fibonacci}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Fibonacci ==");
        StringBuilder first = new StringBuilder();
        for (int n = 0; n <= 10; n++) {
            first.append(n == 0 ? "" : ", ").append(fibonacciBottomUp(n));
        }
        System.out.println("F(0..10) -> " + first);
        // Plain recursion would make about 1.6^50 calls here; with the memo each F(k) is computed once.
        System.out.println("fibonacciMemo(50) -> " + fibonacciMemo(50) + ", fibonacciBottomUp(50) -> " + fibonacciBottomUp(50));
        System.out.println("F(" + MAX_FIBONACCI_N + ") -> " + fibonacciBottomUp(MAX_FIBONACCI_N) + " (the largest that fits in a long)");
        // Edge case: the base cases.
        System.out.println("fibonacciMemo(0) -> " + fibonacciMemo(0) + ", fibonacciMemo(1) -> " + fibonacciMemo(1));
        try {
            fibonacciBottomUp(MAX_FIBONACCI_N + 1);
        } catch (IllegalArgumentException e) {
            System.out.println("fibonacciBottomUp(" + (MAX_FIBONACCI_N + 1) + ") -> error: " + e.getMessage());
        }
    }
}
