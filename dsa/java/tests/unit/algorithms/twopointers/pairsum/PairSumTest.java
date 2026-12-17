package unit.algorithms.twopointers.pairsum;

import algorithms.twopointers.pairsum.PairSum;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link PairSum}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PairSumTest {

    @Test
    void pairSumFindsAPair() {
        assertEquals(List.of(2, 4), PairSum.pairSum(List.of(1, 2, 4, 7, 11, 15), 15));
        assertEquals(List.of(0, 3), PairSum.pairSum(List.of(-3, -1, 0, 2, 5), -1));
    }

    @Test
    void pairSumReturnsEmptyWhenNoPair() {
        assertEquals(List.of(), PairSum.pairSum(List.of(1, 2, 3), 7));
        assertEquals(List.of(), PairSum.pairSum(List.of(), 0));
        assertEquals(List.of(), PairSum.pairSum(List.of(5), 10), "an element cannot pair with itself");
    }

    @Test
    void pairSumDoesNotOverflow() {
        assertEquals(List.of(), PairSum.pairSum(List.of(Integer.MAX_VALUE - 1, Integer.MAX_VALUE), -3));
    }
}
