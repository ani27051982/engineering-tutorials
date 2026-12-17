package regression.algorithms;

import algorithms.backtracking.nqueens.NQueens;
import algorithms.backtracking.permutations.Permutations;
import algorithms.backtracking.ratinamaze.RatInAMaze;
import algorithms.backtracking.subsets.Subsets;
import algorithms.backtracking.sudokusolver.SudokuSolver;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.stream.Stream;

import static regression.algorithms.MoreFixtureSupport.expect;
import static regression.algorithms.MoreFixtureSupport.name;
import static regression.support.Fixtures.intArray;
import static regression.support.Fixtures.intMatrix;

/**
 * Replays {@code algorithms/backtracking.json}: n-queens, sudoku, permutations,
 * subsets, rat in a maze.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BacktrackingFixturesTest {

    private static final JsonNode DOC = Fixtures.load("algorithms/backtracking.json");

    @TestFactory
    Stream<DynamicTest> nQueens() {
        return Fixtures.each(DOC.get("n_queens")).map(c -> DynamicTest.dynamicTest("n_queens(" + c.get("n") + ")", () -> {
            int n = c.get("n").asInt();
            expect(c.get("count"), () -> NQueens.nQueensCount(n), "count");
            if (c.has("solutions")) { // present only for n <= 6
                expect(c.get("solutions"), () -> NQueens.nQueensSolutions(n), "solutions");
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> sudoku() {
        return Fixtures.each(DOC.get("sudoku")).map(c -> DynamicTest.dynamicTest("sudoku: " + name(c), () ->
                expect(c.get("expected"), () -> SudokuSolver.sudokuSolve(intMatrix(c.get("grid"))), "sudoku")));
    }

    @TestFactory
    Stream<DynamicTest> permutations() {
        return Fixtures.each(DOC.get("permutations")).map(c -> DynamicTest.dynamicTest("permutations: " + name(c), () ->
                expect(c.get("expected"), () -> Permutations.permutations(intArray(c.get("items"))), "permutations")));
    }

    @TestFactory
    Stream<DynamicTest> subsets() {
        return Fixtures.each(DOC.get("subsets")).map(c -> DynamicTest.dynamicTest("subsets: " + name(c), () ->
                expect(c.get("expected"), () -> Subsets.subsets(intArray(c.get("items"))), "subsets")));
    }

    @TestFactory
    Stream<DynamicTest> ratInMaze() {
        return Fixtures.each(DOC.get("rat_in_maze")).map(c -> DynamicTest.dynamicTest("rat_in_maze: " + name(c), () ->
                expect(c.get("expected"), () -> RatInAMaze.ratInMaze(intMatrix(c.get("grid"))), "rat_in_maze")));
    }
}
