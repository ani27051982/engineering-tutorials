package regression.algorithms;

import algorithms.twopointers.threesum.ThreeSum;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the two-pointer lessons added by the expansion.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TwoPointersNamedBugsTest {

    /** Not skipping equal values reported [0, 0, 0] several times. */
    @Test
    void threeSumReportsEachValueTripletOnce() {
        assertEquals(List.of(List.of(0, 0, 0)), ThreeSum.threeSum(new int[] {0, 0, 0, 0, 0, 0}, 0));
        assertEquals(List.of(List.of(-1, -1, 2), List.of(-1, 0, 1)), ThreeSum.threeSum(new int[] {-1, -1, -1, 0, 0, 1, 1, 2, 2}, 0));
    }

    /** A hard-coded target of 0 ignored the target argument. */
    @Test
    void threeSumHonoursTheTarget() {
        assertEquals(List.of(List.of(1, 2, 3)), ThreeSum.threeSum(new int[] {3, 2, 1}, 6));
    }
}
