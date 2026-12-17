package unit.algorithms.bitmanipulation.poweroftwo;

import algorithms.bitmanipulation.poweroftwo.PowerOfTwo;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link PowerOfTwo}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PowerOfTwoTest {

    @Test
    void everyPowerOfTwoUpTo2To30() {
        for (int k = 0; k <= 30; k++) {
            assertTrue(PowerOfTwo.isPowerOfTwo(1L << k), "2^" + k);
        }
    }

    @Test
    void nonPowers() {
        assertFalse(PowerOfTwo.isPowerOfTwo(0));
        assertFalse(PowerOfTwo.isPowerOfTwo(3));
        assertFalse(PowerOfTwo.isPowerOfTwo(6));
        assertFalse(PowerOfTwo.isPowerOfTwo(Integer.MAX_VALUE));
        assertFalse(PowerOfTwo.isPowerOfTwo((1L << 30) + 1));
    }

    @Test
    void negatives() {
        assertFalse(PowerOfTwo.isPowerOfTwo(-1));
        assertFalse(PowerOfTwo.isPowerOfTwo(-2));
        assertFalse(PowerOfTwo.isPowerOfTwo(Integer.MIN_VALUE));
    }
}
