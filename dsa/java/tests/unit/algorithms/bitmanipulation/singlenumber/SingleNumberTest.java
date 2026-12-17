package unit.algorithms.bitmanipulation.singlenumber;

import algorithms.bitmanipulation.singlenumber.SingleNumber;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link SingleNumber}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SingleNumberTest {

    @Test
    void examples() {
        assertEquals(1, SingleNumber.singleNumber(new int[] {2, 2, 1}));
        assertEquals(4, SingleNumber.singleNumber(new int[] {4, 1, 2, 1, 2}));
        assertEquals(9, SingleNumber.singleNumber(new int[] {9}));
    }

    @Test
    void negativesAndExtremes() {
        assertEquals(-3, SingleNumber.singleNumber(new int[] {-3, 7, 7}));
        assertEquals(Integer.MAX_VALUE, SingleNumber.singleNumber(new int[] {-5, Integer.MAX_VALUE, -5}));
        assertEquals(0, SingleNumber.singleNumber(new int[] {6, 0, 6}));
    }

    @Test
    void rejectsEmpty() {
        assertThrows(IllegalArgumentException.class, () -> SingleNumber.singleNumber(new int[] {}));
    }
}
