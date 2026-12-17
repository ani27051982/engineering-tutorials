package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java20.lossyconversions.LossyConversions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link LossyConversions}: what the implicit cast in a compound assignment does
 * at run time, the behaviour that Java 20's {@code -Xlint:lossy-conversions} warns about.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LossyConversionsTest {

    @Test
    void byteCompoundAssignmentWrapsAround() {
        assertEquals(54, LossyConversions.addToByte((byte) 10, 300)); // 310 - 256
        assertEquals(110, LossyConversions.addToByte((byte) 10, 100));
        assertEquals(-128, LossyConversions.addToByte((byte) 127, 1));
    }

    @Test
    void intCompoundAssignmentDropsFractions() {
        // Each += truncates: 0 + 0.99 -> 0, three times.
        assertEquals(0, LossyConversions.sumPrices(0.99, 0.99, 0.99));
        // (int) (0 + 1.5) = 1, then (int) (1 + 1.5) = 2: the exact sum 3.0 is never reached.
        assertEquals(2, LossyConversions.sumPrices(1.5, 1.5));
    }

    @Test
    void wideAccumulatorKeepsTheValue() {
        assertEquals(297, LossyConversions.sumPricesInCents(0.99, 0.99, 0.99));
        assertEquals(0, LossyConversions.sumPricesInCents());
    }

    @Test
    void shortMultiplicationOverflows() {
        assertEquals(24464, LossyConversions.square((short) 300)); // 90000 - 65536
        assertEquals(100, LossyConversions.square((short) 10));
    }
}
