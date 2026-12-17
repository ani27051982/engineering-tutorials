package unit.algorithms.bitmanipulation.countsetbits;

import algorithms.bitmanipulation.countsetbits.CountSetBits;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link CountSetBits}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CountSetBitsTest {

    @Test
    void smallValues() {
        assertEquals(0, CountSetBits.countSetBits(0));
        assertEquals(1, CountSetBits.countSetBits(1));
        assertEquals(3, CountSetBits.countSetBits(11));
        assertEquals(1, CountSetBits.countSetBits(1024));
    }

    @Test
    void rangeEdges() {
        assertEquals(31, CountSetBits.countSetBits(Integer.MAX_VALUE));
        assertEquals(1, CountSetBits.countSetBits(1L << 30));
    }

    @Test
    void agreesWithIntegerBitCount() {
        Random random = new Random(19);
        for (int i = 0; i < 1000; i++) {
            int n = random.nextInt(Integer.MAX_VALUE);
            assertEquals(Integer.bitCount(n), CountSetBits.countSetBits(n));
        }
    }

    @Test
    void rejectsOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> CountSetBits.countSetBits(-1));
        assertThrows(IllegalArgumentException.class, () -> CountSetBits.countSetBits(1L << 31));
    }
}
