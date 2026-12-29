package algorithms.backtracking.sudokusolver;

import java.util.Arrays;

/**
 * Sudoku solver: fill a 9x9 grid so every row, column and 3x3 box holds 1..9 once, by
 * backtracking over the empty cells. Exponential in the worst case, fast on real puzzles.
 *
 * @author Animesh Kumar Dubey
 */
public final class SudokuSolver {

    private static final int SIZE = 9;

    private SudokuSolver() {
        // static helpers only
    }

    /**
     * Solves a sudoku. {@code 0} marks an empty cell; the input is not modified.
     *
     * <p>Validation, in this order: exactly 9 rows of 9 cells; every value in 0..9; the givens
     * do not already clash in a row, column or box. Then the search: visit the empty cells in
     * row-major order, try digits 1..9 ascending, recurse when the digit is allowed, and reset
     * the cell to 0 when every digit failed so the caller can try its next digit. For a grid
     * with several solutions this order defines which one is returned.
     *
     * <p>Time is exponential in the number of empty cells in the worst case (at most 9^k), but
     * the row/column/box pruning brings an easy puzzle down to a few thousand checks and a hard
     * one to hundreds of thousands. Smarter solvers pick the cell with the fewest candidates first
     * or use bit masks per unit.
     *
     * @param grid 9 rows of 9 values in 0..9
     * @return a new, fully solved grid
     * @throws IllegalArgumentException if the shape or a value is wrong, the givens clash, or the
     *                                  puzzle has no solution
     */
    public static int[][] sudokuSolve(int[][] grid) {
        if (grid.length != SIZE) {
            throw new IllegalArgumentException("grid must have 9 rows, got " + grid.length);
        }
        for (int[] row : grid) {
            if (row.length != SIZE) {
                throw new IllegalArgumentException("every row must have 9 cells");
            }
        }
        int[][] g = new int[SIZE][];
        for (int r = 0; r < SIZE; r++) {
            for (int v : grid[r]) {
                if (v < 0 || v > 9) {
                    throw new IllegalArgumentException("cells must be 0..9, got " + v);
                }
            }
            g[r] = grid[r].clone();
        }
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                int v = g[r][c];
                if (v != 0) {
                    g[r][c] = 0; // check the given against all the OTHER cells
                    if (!allowed(g, r, c, v)) {
                        throw new IllegalArgumentException("givens clash at row " + r + ", column " + c);
                    }
                    g[r][c] = v;
                }
            }
        }
        if (!fill(g, 0)) {
            throw new IllegalArgumentException("the puzzle has no solution");
        }
        return g;
    }

    /** Fills the empty cells from row-major position {@code pos} on; true on success. */
    private static boolean fill(int[][] g, int pos) {
        while (pos < SIZE * SIZE && g[pos / SIZE][pos % SIZE] != 0) {
            pos++; // skip givens and cells filled further up the recursion
        }
        if (pos == SIZE * SIZE) {
            return true;
        }
        int r = pos / SIZE;
        int c = pos % SIZE;
        for (int v = 1; v <= 9; v++) {
            if (allowed(g, r, c, v)) {
                g[r][c] = v;
                if (fill(g, pos + 1)) {
                    return true;
                }
            }
        }
        g[r][c] = 0; // restore, or later cells would see a stale digit
        return false;
    }

    /** True when {@code v} is not yet in row r, column c or the box holding (r, c). */
    private static boolean allowed(int[][] g, int r, int c, int v) {
        for (int k = 0; k < SIZE; k++) {
            if (g[r][k] == v || g[k][c] == v) {
                return false;
            }
        }
        int boxRow = 3 * (r / 3); // integer division: 0, 3 or 6
        int boxCol = 3 * (c / 3);
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                if (g[boxRow + i][boxCol + j] == v) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Demo of the sudoku solver: fills a classic puzzle by backtracking over the empty cells and
     * prints the solved grid, leaves the input untouched, then catches two errors (clashing
     * givens and a wrong shape).
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.backtracking.sudokusolver.SudokuSolver}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Sudoku solver ==");
        int[][] puzzle = {
            {5, 3, 0, 0, 7, 0, 0, 0, 0},
            {6, 0, 0, 1, 9, 5, 0, 0, 0},
            {0, 9, 8, 0, 0, 0, 0, 6, 0},
            {8, 0, 0, 0, 6, 0, 0, 0, 3},
            {4, 0, 0, 8, 0, 3, 0, 0, 1},
            {7, 0, 0, 0, 2, 0, 0, 0, 6},
            {0, 6, 0, 0, 0, 0, 2, 8, 0},
            {0, 0, 0, 4, 1, 9, 0, 0, 5},
            {0, 0, 0, 0, 8, 0, 0, 7, 9},
        };
        // Try 1..9 in each empty cell; a digit that leads to a dead end is reset to 0 on the way back.
        int[][] solved = sudokuSolve(puzzle);
        System.out.println("sudokuSolve(puzzle with 51 empty cells) ->");
        for (int[] row : solved) {
            StringBuilder line = new StringBuilder("  ");
            for (int v : row) {
                line.append(v);
            }
            System.out.println(line);
        }
        System.out.println("input afterwards, first row -> " + Arrays.toString(puzzle[0]) + " (not modified)");
        try {
            int[][] clash = new int[9][9];
            clash[0][0] = 5;
            clash[0][8] = 5; // two 5s in row 0
            sudokuSolve(clash);
        } catch (IllegalArgumentException e) {
            System.out.println("sudokuSolve(two 5s in row 0) -> error: " + e.getMessage());
        }
        // Edge case handled as an error: the grid must be exactly 9x9.
        try {
            sudokuSolve(new int[4][4]);
        } catch (IllegalArgumentException e) {
            System.out.println("sudokuSolve(4x4 grid) -> error: " + e.getMessage());
        }
    }
}
