package unit.algorithms.backtracking.nqueens;

import algorithms.backtracking.nqueens.NQueens;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link NQueens}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NQueensTest {

    @Test
    void smallBoards() {
        assertEquals(List.of(List.of()), NQueens.nQueensSolutions(0));
        assertEquals(List.of(List.of(0)), NQueens.nQueensSolutions(1));
        assertEquals(List.of(), NQueens.nQueensSolutions(2));
        assertEquals(List.of(), NQueens.nQueensSolutions(3));
        assertEquals(List.of(List.of(1, 3, 0, 2), List.of(2, 0, 3, 1)), NQueens.nQueensSolutions(4));
    }

    @Test
    void knownCounts() {
        long[] expected = {1, 1, 0, 0, 2, 10, 4, 40, 92};
        for (int n = 0; n < expected.length; n++) {
            assertEquals(expected[n], NQueens.nQueensCount(n), "n = " + n);
        }
    }

    @Test
    void solutionsAreValidAndLexicographic() {
        List<List<Integer>> solutions = NQueens.nQueensSolutions(6);
        assertEquals(4, solutions.size());
        for (List<Integer> s : solutions) {
            for (int r1 = 0; r1 < s.size(); r1++) {
                for (int r2 = r1 + 1; r2 < s.size(); r2++) {
                    assertNotEquals(s.get(r1), s.get(r2));
                    assertNotEquals(r2 - r1, Math.abs(s.get(r2) - s.get(r1)));
                }
            }
        }
        for (int i = 1; i < solutions.size(); i++) {
            assertEquals(-1, Integer.signum(compare(solutions.get(i - 1), solutions.get(i))));
        }
    }

    private static int compare(List<Integer> a, List<Integer> b) {
        for (int i = 0; i < a.size(); i++) {
            int c = Integer.compare(a.get(i), b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    @Test
    void rejectsNegativeN() {
        assertThrows(IllegalArgumentException.class, () -> NQueens.nQueensSolutions(-1));
        assertThrows(IllegalArgumentException.class, () -> NQueens.nQueensCount(-1));
    }
}
