package algorithms.backtracking.nqueens;

import java.util.ArrayList;
import java.util.List;

/**
 * N-queens: place n queens on an n x n board so that no two share a row, column or diagonal.
 * Backtracking, one queen per row, with O(1) conflict checks. O(n!) time in the worst case.
 *
 * @author Animesh Kumar Dubey
 */
public final class NQueens {

    private NQueens() {
        // static helpers only
    }

    /**
     * All solutions, each as the queen's column for every row (row 0 first, 0-based), in
     * lexicographic order.
     *
     * <p>Row by row, try columns 0..n-1; a column is allowed when no earlier queen uses the same
     * column, the same "\" diagonal ({@code row - col} constant) or the same "/" diagonal
     * ({@code row + col} constant). Three boolean arrays make each check O(1). Trying columns in
     * increasing order is what makes the output lexicographic. {@code n = 0} has one solution,
     * the empty placement. O(n!) time in the worst case (far less in practice thanks to pruning),
     * O(n) extra space plus the output.
     *
     * @param n the board size, {@code >= 0}
     * @return every solution; empty for n = 2 and n = 3
     * @throws IllegalArgumentException if {@code n < 0}
     */
    public static List<List<Integer>> nQueensSolutions(int n) {
        List<List<Integer>> out = new ArrayList<>();
        new Search(n, out).place(0);
        return out;
    }

    /**
     * Number of solutions, without storing them (same search as {@link #nQueensSolutions}).
     * O(n!) time, O(n) space. Known values: 1, 1, 0, 0, 2, 10, 4, 40, 92 for n = 0..8.
     *
     * @param n the board size, {@code >= 0}
     * @return the number of solutions
     * @throws IllegalArgumentException if {@code n < 0}
     */
    public static long nQueensCount(int n) {
        Search search = new Search(n, null);
        search.place(0);
        return search.count;
    }

    /** The recursive search; {@code out == null} means "count only". */
    private static final class Search {
        private final int n;
        private final List<List<Integer>> out;
        private final int[] columns;
        private final boolean[] usedColumn;
        private final boolean[] usedDiagonal;     // index row - col + n - 1
        private final boolean[] usedAntiDiagonal; // index row + col
        private long count;

        Search(int n, List<List<Integer>> out) {
            if (n < 0) {
                throw new IllegalArgumentException("n must be >= 0, got " + n);
            }
            this.n = n;
            this.out = out;
            this.columns = new int[n];
            this.usedColumn = new boolean[n];
            this.usedDiagonal = new boolean[Math.max(0, 2 * n - 1)];
            this.usedAntiDiagonal = new boolean[Math.max(0, 2 * n - 1)];
        }

        void place(int row) {
            if (row == n) {
                count++;
                if (out != null) {
                    List<Integer> solution = new ArrayList<>(n);
                    for (int c : columns) {
                        solution.add(c);
                    }
                    out.add(solution);
                }
                return;
            }
            for (int col = 0; col < n; col++) {
                int d = row - col + n - 1;
                int a = row + col;
                if (usedColumn[col] || usedDiagonal[d] || usedAntiDiagonal[a]) {
                    continue; // attacked: prune this whole subtree
                }
                columns[row] = col;
                usedColumn[col] = usedDiagonal[d] = usedAntiDiagonal[a] = true;
                place(row + 1);
                usedColumn[col] = usedDiagonal[d] = usedAntiDiagonal[a] = false; // undo on the way back
            }
        }
    }
}
