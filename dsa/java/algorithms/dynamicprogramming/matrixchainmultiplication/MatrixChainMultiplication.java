package algorithms.dynamicprogramming.matrixchainmultiplication;

import java.util.Arrays;

/**
 * Matrix chain multiplication: the cheapest order in which to multiply a chain of matrices.
 * Matrix multiplication is associative, so every parenthesisation gives the same product,
 * but the number of scalar multiplications can differ by orders of magnitude.
 * O(n^3) time, O(n^2) space for n matrices.
 *
 * @author Animesh Kumar Dubey
 */
public final class MatrixChainMultiplication {

    private MatrixChainMultiplication() {
        // static helpers only
    }

    /**
     * The answer: the minimum cost and one optimal parenthesisation.
     *
     * @param cost             minimum number of scalar multiplications
     * @param parenthesization the optimal order, e.g. {@code "((A1(A2A3))A4)"}
     */
    public record Result(long cost, String parenthesization) {
    }

    /**
     * Cheapest way to multiply {@code A1 ... An}, where {@code Ai} is a
     * {@code dims[i-1] x dims[i]} matrix (so {@code n = dims.length - 1}).
     *
     * <p>{@code cost[i][j]} = cheapest product of {@code Ai..Aj}; {@code cost[i][i] = 0}. For a
     * longer chain the last multiplication splits it at some {@code k}:
     * {@code (Ai..Ak)(Ak+1..Aj)}, costing {@code cost[i][k] + cost[k+1][j] +
     * dims[i-1] * dims[k] * dims[j]} ({@code dims[k]} is the dimension the two halves share).
     * Chains are filled by increasing length so both halves are already known.
     *
     * <p>Tie-break: {@code k} is scanned upwards and replaced only on a strictly smaller cost,
     * so the smallest optimal split wins ({@code [10, 10, 10, 10]} gives {@code "(A1(A2A3))"}).
     * O(n^3) time, O(n^2) space.
     *
     * @param dims the chain's dimensions, length {@code >= 2}, all positive
     * @return the minimum cost and the matching parenthesisation (every product of two or more
     *         matrices wrapped in one pair of parentheses, one matrix is {@code "A1"})
     * @throws IllegalArgumentException if there is no matrix or a dimension is not positive
     */
    public static Result matrixChain(int[] dims) {
        if (dims.length < 2) {
            throw new IllegalArgumentException("need at least one matrix (two dimensions), got " + dims.length);
        }
        for (int d : dims) {
            if (d <= 0) {
                throw new IllegalArgumentException("dimensions must be positive, got " + d);
            }
        }
        int n = dims.length - 1;
        long[][] cost = new long[n + 1][n + 1]; // 1-based matrix indices
        int[][] split = new int[n + 1][n + 1];
        for (int length = 2; length <= n; length++) {
            for (int i = 1; i + length - 1 <= n; i++) {
                int j = i + length - 1;
                cost[i][j] = Long.MAX_VALUE;
                for (int k = i; k < j; k++) {
                    long candidate = cost[i][k] + cost[k + 1][j] + (long) dims[i - 1] * dims[k] * dims[j];
                    if (candidate < cost[i][j]) { // strict: keep the smallest optimal k
                        cost[i][j] = candidate;
                        split[i][j] = k;
                    }
                }
            }
        }
        StringBuilder out = new StringBuilder();
        writeParens(split, 1, n, out);
        return new Result(cost[1][n], out.toString());
    }

    /** Appends the parenthesisation of {@code Ai..Aj} using the recorded best splits. */
    private static void writeParens(int[][] split, int i, int j, StringBuilder out) {
        if (i == j) {
            out.append('A').append(i);
            return;
        }
        out.append('(');
        writeParens(split, i, split[i][j], out);
        writeParens(split, split[i][j] + 1, j, out);
        out.append(')');
    }

    /**
     * Demo of matrix-chain multiplication: the cheapest order to multiply a chain of matrices
     * and the parenthesisation that achieves it, showing how much the order matters. Ends with
     * an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Matrix-chain multiplication ==");
        // A1 is 10x30, A2 is 30x5, A3 is 5x60.
        int[] dims = {10, 30, 5, 60};
        Result r = matrixChain(dims);
        // (A1A2)A3 costs 10*30*5 + 10*5*60 = 4500; A1(A2A3) would cost 9000 + 18000 = 27000.
        System.out.println("matrixChain(" + Arrays.toString(dims) + ") -> cost " + r.cost() + ", " + r.parenthesization());
        Result longer = matrixChain(new int[] {40, 20, 30, 10, 30});
        System.out.println("matrixChain([40, 20, 30, 10, 30]) -> cost " + longer.cost() + ", " + longer.parenthesization());
        // Edge case: a single matrix needs no multiplication.
        Result one = matrixChain(new int[] {5, 7});
        System.out.println("matrixChain([5, 7]) -> cost " + one.cost() + ", " + one.parenthesization());
        try {
            matrixChain(new int[] {5});
        } catch (IllegalArgumentException e) {
            System.out.println("matrixChain([5]) -> error: " + e.getMessage());
        }
    }
}
