package unit.algorithms.slidingwindow.maxsumsubarray;

import algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link MaxSumSubarray}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MaxSumSubarrayTest {

    @Test
    void classic() {
        assertEquals(9, MaxSumSubarray.maxSumSubarray(new int[] {2, 1, 5, 1, 3, 2}, 3));
    }

    @Test
    void windowIsTheWholeArrayOrOneElement() {
        assertEquals(14, MaxSumSubarray.maxSumSubarray(new int[] {2, 1, 5, 1, 3, 2}, 6));
        assertEquals(5, MaxSumSubarray.maxSumSubarray(new int[] {2, 1, 5, 1, 3, 2}, 1));
    }

    @Test
    void allNegative() {
        assertEquals(-7, MaxSumSubarray.maxSumSubarray(new int[] {-8, -7, -9}, 1));
        assertEquals(-15, MaxSumSubarray.maxSumSubarray(new int[] {-8, -7, -9}, 2));
    }

    @Test
    void lastWindowCounts() {
        assertEquals(10, MaxSumSubarray.maxSumSubarray(new int[] {1, 1, 1, 5, 5}, 2));
    }

    @Test
    void sumsUseLong() {
        int max = Integer.MAX_VALUE;
        assertEquals(2L * max, MaxSumSubarray.maxSumSubarray(new int[] {max, max}, 2));
    }

    @Test
    void rejectsBadK() {
        assertThrows(IllegalArgumentException.class, () -> MaxSumSubarray.maxSumSubarray(new int[] {1, 2}, 0));
        assertThrows(IllegalArgumentException.class, () -> MaxSumSubarray.maxSumSubarray(new int[] {1, 2}, 3));
        assertThrows(IllegalArgumentException.class, () -> MaxSumSubarray.maxSumSubarray(new int[] {}, 1));
    }
}
