package regression.algorithms;

import algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets;
import algorithms.bitmanipulation.countsetbits.CountSetBits;
import algorithms.bitmanipulation.poweroftwo.PowerOfTwo;
import algorithms.bitmanipulation.singlenumber.SingleNumber;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Named regressions for the bit-manipulation lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BitManipulationNamedBugsTest {

    /** An arithmetic shift on a negative input never reached 0 and looped forever. */
    @Test
    @Timeout(2)
    void countSetBitsRejectsNegativesInsteadOfLooping() {
        assertThrows(IllegalArgumentException.class, () -> CountSetBits.countSetBits(-1));
    }

    /** {@code n & (n - 1) == 0} alone said 0 is a power of two. */
    @Test
    void zeroIsNotAPowerOfTwo() {
        assertFalse(PowerOfTwo.isPowerOfTwo(0));
        assertFalse(PowerOfTwo.isPowerOfTwo(Integer.MIN_VALUE));
    }

    /** Starting the XOR at nums[0] and XOR-ing it again cancelled the first element. */
    @Test
    void singleNumberStartsTheAccumulatorAtZero() {
        assertEquals(4, SingleNumber.singleNumber(new int[] {4, 1, 1}));
    }

    /** Reading bit n-1-i reversed the elements; {@code mask < 2^n - 1} dropped the full set. */
    @Test
    void bitmaskSubsetsBitIIsItemIAndFullSetIsLast() {
        List<List<Integer>> subsets = BitmaskSubsets.bitmaskSubsets(new int[] {1, 2, 3});
        assertEquals(List.of(1), subsets.get(1));
        assertEquals(List.of(1, 2, 3), subsets.get(7));
        assertEquals(8, subsets.size());
    }
}
