package regression.algorithms;

import algorithms.divideandconquer.closestpair.ClosestPair;
import algorithms.divideandconquer.mergesort.MergeSortInversions;
import algorithms.divideandconquer.quickselect.QuickSelect;
import algorithms.divideandconquer.strassen.Strassen;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the divide-and-conquer lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DivideAndConquerNamedBugsTest {

    /** {@code <} instead of {@code <=} in the merge counted equal pairs as inversions. */
    @Test
    void equalValuesAreNotInversions() {
        assertEquals(0, MergeSortInversions.mergeSortCountInversions(new int[] {2, 2, 2, 2}).inversions());
    }

    /** Adding 1 instead of the number of remaining left values undercounted. */
    @Test
    void crossInversionsCountAllRemainingLeftValues() {
        assertEquals(9, MergeSortInversions.mergeSortCountInversions(new int[] {4, 5, 6, 1, 2, 3}).inversions());
    }

    /** Treating k as 0-based returned the second smallest for k = 1. */
    @Test
    void quickselectKIsOneBased() {
        assertEquals(1, QuickSelect.quickselect(new int[] {3, 1, 2}, 1));
    }

    /** A partition that does not move on equal values looped forever. */
    @Test
    @Timeout(5)
    void quickselectTerminatesOnAllEqualInput() {
        int[] same = new int[500];
        Arrays.fill(same, 4);
        assertEquals(4, QuickSelect.quickselect(same, 250));
    }

    /** Only recursing into the halves missed the closest pair that straddles the split. */
    @Test
    void closestPairChecksTheStrip() {
        assertEquals(1, ClosestPair.closestPair(new int[][] {{0, 0}, {10, 0}, {20, 0}, {30, 0}, {31, 0}, {50, 0}, {60, 0}}));
    }

    /** Returning the root distance (as a float) instead of the exact squared distance. */
    @Test
    void closestPairReturnsTheSquaredDistance() {
        assertEquals(2, ClosestPair.closestPair(new int[][] {{0, 0}, {1, 1}}));
    }

    /** Not stripping the padding returned a 4x4 result for a 3x3 product. */
    @Test
    void strassenStripsThePadding() {
        long[][] product = Strassen.strassen(new int[][] {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}, new int[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}});
        assertArrayEquals(new long[][] {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}}, product);
    }

    /** A sign error in C22 = M1 - M2 + M3 + M6 broke the bottom-right entry. */
    @Test
    void strassenBottomRightQuadrant() {
        assertEquals(50, Strassen.strassen(new int[][] {{1, 2}, {3, 4}}, new int[][] {{5, 6}, {7, 8}})[1][1]);
    }
}
