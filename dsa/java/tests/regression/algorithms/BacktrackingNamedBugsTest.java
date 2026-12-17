package regression.algorithms;

import algorithms.backtracking.nqueens.NQueens;
import algorithms.backtracking.permutations.Permutations;
import algorithms.backtracking.ratinamaze.RatInAMaze;
import algorithms.backtracking.subsets.Subsets;
import algorithms.backtracking.sudokusolver.SudokuSolver;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Named regressions for the backtracking lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BacktrackingNamedBugsTest {

    /** Checking only one diagonal direction found far more than 2 "solutions" for n = 4. */
    @Test
    void nQueensChecksBothDiagonals() {
        assertEquals(2, NQueens.nQueensCount(4));
        assertEquals(92, NQueens.nQueensCount(8));
    }

    /** n = 2 and n = 3 returned a partial board instead of no solution. */
    @Test
    void nQueensHasNoSolutionForTwoAndThree() {
        assertEquals(List.of(), NQueens.nQueensSolutions(2));
        assertEquals(List.of(), NQueens.nQueensSolutions(3));
    }

    /** A grid whose givens already clash was "solved" around the clash. */
    @Test
    void sudokuRejectsClashingGivens() {
        int[][] grid = new int[9][9];
        grid[0][0] = 5;
        grid[8][0] = 5;
        assertThrows(IllegalArgumentException.class, () -> SudokuSolver.sudokuSolve(grid));
    }

    /** Swap-based generation produced [1,2,3],[1,3,2],[2,1,3],[2,3,1],[3,2,1],[3,1,2]. */
    @Test
    void permutationsFollowIndexOrderNotSwapOrder() {
        assertEquals(List.of(3, 1, 2), Permutations.permutations(new int[] {1, 2, 3}).get(4));
    }

    /** Adding the live list instead of a copy made every subset come out empty. */
    @Test
    void subsetsAreCopies() {
        assertEquals(List.of(List.of(), List.of(1), List.of(1, 2), List.of(2)), Subsets.subsets(new int[] {1, 2}));
    }

    /** Allowing only D and R moves missed every path that has to go up or left. */
    @Test
    void ratInMazeUsesAllFourMoves() {
        int[][] maze = {{1, 0, 1, 1, 1}, {1, 0, 1, 0, 1}, {1, 1, 1, 0, 1}};
        assertEquals(List.of("DDRRUURRDD"), RatInAMaze.ratInMaze(maze));
    }

    /** Forgetting to unmark a cell on the way back lost paths in an open 3x3 grid. */
    @Test
    void ratInMazeUnmarksCells() {
        assertEquals(12, RatInAMaze.ratInMaze(new int[][] {{1, 1, 1}, {1, 1, 1}, {1, 1, 1}}).size());
    }
}
