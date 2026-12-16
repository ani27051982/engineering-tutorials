package unit.algorithms.twopointers;

import algorithms.twopointers.TwoPointers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for {@link TwoPointers}. */
@Tag("unit")
class TwoPointersTest {

    @Test
    void pairSumFindsAPair() {
        assertEquals(List.of(2, 4), TwoPointers.pairSum(List.of(1, 2, 4, 7, 11, 15), 15));
        assertEquals(List.of(0, 3), TwoPointers.pairSum(List.of(-3, -1, 0, 2, 5), -1));
    }

    @Test
    void pairSumReturnsEmptyWhenNoPair() {
        assertEquals(List.of(), TwoPointers.pairSum(List.of(1, 2, 3), 7));
        assertEquals(List.of(), TwoPointers.pairSum(List.of(), 0));
        assertEquals(List.of(), TwoPointers.pairSum(List.of(5), 10), "an element cannot pair with itself");
    }

    @Test
    void pairSumDoesNotOverflow() {
        assertEquals(List.of(),
                TwoPointers.pairSum(List.of(Integer.MAX_VALUE - 1, Integer.MAX_VALUE), -3));
    }

    @Test
    void removeDuplicates() {
        assertEquals(List.of(0, 1, 2, 3, 4), TwoPointers.removeDuplicates(List.of(0, 0, 1, 1, 1, 2, 2, 3, 3, 4)));
        assertEquals(List.of(), TwoPointers.removeDuplicates(List.<Integer>of()));
        assertEquals(List.of(-1), TwoPointers.removeDuplicates(List.of(-1, -1, -1)));
    }

    @Test
    void isPalindrome() {
        assertTrue(TwoPointers.isPalindrome("A man, a plan, a canal: Panama"));
        assertTrue(TwoPointers.isPalindrome(""));
        assertTrue(TwoPointers.isPalindrome(" .,"));
        assertTrue(TwoPointers.isPalindrome("No 'x' in Nixon"));
        assertFalse(TwoPointers.isPalindrome("race a car"));
        assertFalse(TwoPointers.isPalindrome("ab"));
        assertFalse(TwoPointers.isPalindrome("0P"), "digits and letters are different characters");
    }

    @Test
    void maxArea() {
        assertEquals(49, TwoPointers.maxArea(List.of(1, 8, 6, 2, 5, 4, 8, 3, 7)));
        assertEquals(16, TwoPointers.maxArea(List.of(4, 3, 2, 1, 4)));
        assertEquals(0, TwoPointers.maxArea(List.of(2)));
        assertEquals(0, TwoPointers.maxArea(List.of()));
    }
}
