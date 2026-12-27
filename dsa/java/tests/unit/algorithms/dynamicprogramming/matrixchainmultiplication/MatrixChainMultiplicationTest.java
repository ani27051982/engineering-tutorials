package unit.algorithms.dynamicprogramming.matrixchainmultiplication;

import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link MatrixChainMultiplication}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MatrixChainMultiplicationTest {

    @Test
    void oneAndTwoMatrices() {
        assertEquals(new Result(0, "A1"), MatrixChainMultiplication.matrixChain(new int[] {10, 20}));
        assertEquals(new Result(6000, "(A1A2)"), MatrixChainMultiplication.matrixChain(new int[] {10, 20, 30}));
    }

    @Test
    void classicChains() {
        assertEquals(new Result(4500, "((A1A2)A3)"), MatrixChainMultiplication.matrixChain(new int[] {10, 30, 5, 60}));
        assertEquals(new Result(26000, "((A1(A2A3))A4)"),
                MatrixChainMultiplication.matrixChain(new int[] {40, 20, 30, 10, 30}));
        assertEquals(15125, MatrixChainMultiplication.matrixChain(new int[] {30, 35, 15, 5, 10, 20, 25}).cost());
    }

    @Test
    @DisplayName("ties pick the smallest split k")
    void tieBreak() {
        assertEquals("(A1(A2A3))", MatrixChainMultiplication.matrixChain(new int[] {10, 10, 10, 10}).parenthesization());
        assertEquals("(A1(A2(A3A4)))", MatrixChainMultiplication.matrixChain(new int[] {2, 2, 2, 2, 2}).parenthesization());
    }

    @Test
    void largeCostUsesLong() {
        // 3000^3 = 2.7e10 does not fit in an int
        assertEquals(27_000_000_000L, MatrixChainMultiplication.matrixChain(new int[] {3000, 3000, 3000}).cost());
    }

    @Test
    void rejectsBadDimensions() {
        assertThrows(IllegalArgumentException.class, () -> MatrixChainMultiplication.matrixChain(new int[] {}));
        assertThrows(IllegalArgumentException.class, () -> MatrixChainMultiplication.matrixChain(new int[] {5}));
        assertThrows(IllegalArgumentException.class, () -> MatrixChainMultiplication.matrixChain(new int[] {5, 0, 3}));
        assertThrows(IllegalArgumentException.class, () -> MatrixChainMultiplication.matrixChain(new int[] {5, -1}));
    }

    @Test
    @DisplayName("a split whose cost overflows long never beats one that fits")
    void overflowingSplitIsNotChosen() {
        // The split (A1(A2A3)) needs 2^66 multiplications for A2A3 alone. In plain long arithmetic
        // that wraps to 0, and the worst order looks like the best.
        assertEquals(new Result(1L << 45, "((A1A2)A3)"),
                MatrixChainMultiplication.matrixChain(new int[] {1, 1 << 22, 1 << 22, 1 << 22}));
    }

    @Test
    @DisplayName("a minimum cost that does not fit in a long is an error, not a wrapped number")
    void costAboveLongIsAnError() {
        assertThrows(ArithmeticException.class,
                () -> MatrixChainMultiplication.matrixChain(new int[] {3_000_000, 3_000_000, 3_000_000}));
        assertThrows(ArithmeticException.class, () -> MatrixChainMultiplication.matrixChain(
                new int[] {2_000_000, 2_000_000, 1_000_000, 2_000_000, 2_000_000}));
    }
}
