package unit.algorithms.twopointers.threesum;

import algorithms.twopointers.threesum.ThreeSum;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link ThreeSum}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ThreeSumTest {

    @Test
    void classic() {
        assertEquals(List.of(List.of(-1, -1, 2), List.of(-1, 0, 1)), ThreeSum.threeSum(new int[] {-1, 0, 1, 2, -1, -4}, 0));
    }

    @Test
    void fewerThanThreeOrNoHit() {
        assertEquals(List.of(), ThreeSum.threeSum(new int[] {}, 0));
        assertEquals(List.of(), ThreeSum.threeSum(new int[] {0, 0}, 0));
        assertEquals(List.of(), ThreeSum.threeSum(new int[] {1, 2, 3}, 100));
    }

    @Test
    @DisplayName("many duplicates still give each value triplet once")
    void duplicates() {
        assertEquals(List.of(List.of(0, 0, 0)), ThreeSum.threeSum(new int[] {0, 0, 0, 0, 0}, 0));
        assertEquals(List.of(List.of(-2, 0, 2), List.of(-2, 1, 1), List.of(0, 0, 0)),
                ThreeSum.threeSum(new int[] {-2, -2, 0, 0, 0, 1, 1, 2, 2}, 0));
    }

    @Test
    void nonZeroTargetAndInputUntouched() {
        int[] nums = {5, 1, 4, 2, 3};
        assertEquals(List.of(List.of(1, 3, 5), List.of(2, 3, 4)), ThreeSum.threeSum(nums, 9));
        assertArrayEquals(new int[] {5, 1, 4, 2, 3}, nums);
    }

    @Test
    void largeValuesDoNotOverflow() {
        int max = Integer.MAX_VALUE;
        assertEquals(List.of(List.of(max, max, max)), ThreeSum.threeSum(new int[] {max, max, max}, 3L * max));
    }
}
