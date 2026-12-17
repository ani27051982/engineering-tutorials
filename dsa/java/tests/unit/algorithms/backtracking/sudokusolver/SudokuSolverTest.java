package unit.algorithms.backtracking.sudokusolver;

import algorithms.backtracking.sudokusolver.SudokuSolver;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link SudokuSolver}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SudokuSolverTest {

    private static final int[][] PUZZLE = {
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

    private static int[][] copy(int[][] g) {
        int[][] c = new int[g.length][];
        for (int i = 0; i < g.length; i++) {
            c[i] = g[i].clone();
        }
        return c;
    }

    private static void assertValidSolution(int[][] puzzle, int[][] solved) {
        for (int i = 0; i < 9; i++) {
            Set<Integer> row = new HashSet<>();
            Set<Integer> col = new HashSet<>();
            Set<Integer> box = new HashSet<>();
            for (int j = 0; j < 9; j++) {
                row.add(solved[i][j]);
                col.add(solved[j][i]);
                box.add(solved[3 * (i / 3) + j / 3][3 * (i % 3) + j % 3]);
                if (puzzle[i][j] != 0) {
                    assertEquals(puzzle[i][j], solved[i][j], "givens must be kept");
                }
            }
            Set<Integer> digits = Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9);
            assertEquals(digits, row);
            assertEquals(digits, col);
            assertEquals(digits, box);
        }
    }

    @Test
    void solvesAndLeavesInputUntouched() {
        int[][] before = copy(PUZZLE);
        int[][] solved = SudokuSolver.sudokuSolve(PUZZLE);
        assertValidSolution(PUZZLE, solved);
        assertArrayEquals(before, PUZZLE);
    }

    @Test
    void solvedGridComesBackAsIs() {
        int[][] solved = SudokuSolver.sudokuSolve(PUZZLE);
        assertArrayEquals(solved, SudokuSolver.sudokuSolve(solved));
    }

    @Test
    void emptyGridFollowsTheSearchOrder() {
        int[][] solved = SudokuSolver.sudokuSolve(new int[9][9]);
        assertArrayEquals(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9}, solved[0]); // digits ascending, row-major
        assertValidSolution(new int[9][9], solved);
    }

    @Test
    void rejectsWrongShape() {
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(new int[8][9]));
        int[][] ragged = copy(PUZZLE);
        ragged[4] = new int[8];
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(ragged));
    }

    @Test
    void rejectsValuesOutOfRange() {
        int[][] g = copy(PUZZLE);
        g[0][2] = 10;
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(g));
        g[0][2] = -1;
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(g));
    }

    @Test
    void rejectsClashingGivens() {
        int[][] row = copy(PUZZLE);
        row[0][2] = 5; // 5 already in row 0
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(row));
        int[][] box = copy(PUZZLE);
        box[1][1] = 9; // 9 already in the top-left box (row 2, col 1)
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(box));
    }

    @Test
    void rejectsUnsolvablePuzzle() {
        int[][] g = new int[9][9];
        // Cell (0, 0) sees 1..8 in its row and 9 in its column: no candidate, but no clash.
        for (int c = 1; c < 9; c++) {
            g[0][c] = c;
        }
        g[1][0] = 9;
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(g));
    }
}
