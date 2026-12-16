package unit.algorithms.searching.binarysearchonanswer;

import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Unit tests for {@link BinarySearchOnAnswer}. */
@Tag("unit")
class BinarySearchOnAnswerTest {

    @Test
    void integerSquareRoot() {
        assertEquals(0, BinarySearchOnAnswer.integerSquareRoot(0));
        assertEquals(1, BinarySearchOnAnswer.integerSquareRoot(3));
        assertEquals(2, BinarySearchOnAnswer.integerSquareRoot(4));
        assertEquals(31, BinarySearchOnAnswer.integerSquareRoot(1023));
        assertEquals(3_037_000_499L, BinarySearchOnAnswer.integerSquareRoot(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.integerSquareRoot(-1));
    }
}
