package regression.algorithms;

import algorithms.dynamicprogramming.editdistance.EditDistance;
import algorithms.dynamicprogramming.knapsack.Knapsack;
import algorithms.dynamicprogramming.longestincreasingsubsequence.LongestIncreasingSubsequence;
import algorithms.dynamicprogramming.matrixchainmultiplication.MatrixChainMultiplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the dynamic-programming lessons: the ones added by the expansion, plus
 * the 0/1 knapsack.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DynamicProgrammingNamedBugsTest {

    /** A non-strict comparison (or an upper-bound search in patience sorting) counted 7,7,7,7 as length 4. */
    @Test
    void lisIsStrictlyIncreasing() {
        assertEquals(1, LongestIncreasingSubsequence.lisLength(new int[] {7, 7, 7, 7}));
        assertEquals(List.of(7), LongestIncreasingSubsequence.lisSequence(new int[] {7, 7, 7, 7}));
    }

    /** Rebuilding the sequence from the patience piles returned [2, 3, 7, 18], not the canonical one. */
    @Test
    void lisSequenceIsTheCanonicalOneNotThePatienceReconstruction() {
        assertEquals(List.of(2, 5, 7, 101), LongestIncreasingSubsequence.lisSequence(new int[] {10, 9, 2, 5, 3, 7, 101, 18}));
    }

    /** First row/column left at 0 made the distance to an empty string 0. */
    @Test
    void editDistanceToEmptyStringIsTheLength() {
        assertEquals(3, EditDistance.editDistance("", "abc"));
        assertEquals(4, EditDistance.editDistance("abcd", ""));
    }

    /** Charging 2 for a substitution (delete + insert) gave 2 for "cat" -> "cut". */
    @Test
    void substitutionCostsOne() {
        assertEquals(1, EditDistance.editDistance("cat", "cut"));
    }

    /** A case-insensitive compare treated "A" and "a" as equal. */
    @Test
    void editDistanceIsCaseSensitive() {
        assertEquals(1, EditDistance.editDistance("A", "a"));
    }

    /** Taking the last minimising split (<= instead of <) produced "((A1A2)A3)" on ties. */
    @Test
    void matrixChainTakesTheFirstMinimisingSplit() {
        assertEquals("(A1(A2A3))", MatrixChainMultiplication.matrixChain(new int[] {10, 10, 10, 10}).parenthesization());
    }

    /** Using dims[k+1] instead of dims[k] as the shared dimension gave a wrong cost. */
    @Test
    void matrixChainUsesTheSharedDimension() {
        assertEquals(4500, MatrixChainMultiplication.matrixChain(new int[] {10, 30, 5, 60}).cost());
    }

    /** An int table wrapped the total of two items worth 2 * 10^9 each and answered 2 * 10^9. */
    @Test
    void knapsackTotalAbove32Bits() {
        assertEquals(4_000_000_000L,
                Knapsack.knapsack(new int[] {1, 1}, new int[] {2_000_000_000, 2_000_000_000}, 2));
    }

    /** A split costing 2^66 wrapped to 0 and was chosen as the cheapest. */
    @Test
    void matrixChainOverflowingSplitIsNotChosen() {
        assertEquals(new MatrixChainMultiplication.Result(35_184_372_088_832L, "((A1A2)A3)"),
                MatrixChainMultiplication.matrixChain(new int[] {1, 4_194_304, 4_194_304, 4_194_304}));
    }
}
