package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.tutorials.java17.floatingpoint.StrictFloatingPointExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StrictFloatingPointExample} (JEP 306): since Java 17 every floating-point
 * operation is strict IEEE 754, so a {@code strictfp} method and a plain one agree exactly.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StrictFloatingPointExampleTest {

    /** Overflow in an intermediate result is not hidden by extended precision. */
    @Test
    void intermediateOverflowGivesInfinity() {
        assertEquals(Double.POSITIVE_INFINITY, StrictFloatingPointExample.doubleThenHalve(Double.MAX_VALUE));
        assertEquals(Double.POSITIVE_INFINITY, StrictFloatingPointExample.doubleThenHalveStrict(Double.MAX_VALUE));
    }

    /** Plain and strictfp methods agree bit for bit on ordinary values, too. */
    @Test
    void strictAndDefaultAgree() {
        for (double x : new double[] {0.0, -0.0, 1.5, -3.25e300, Double.MIN_VALUE, Double.NaN}) {
            assertEquals(Double.doubleToRawLongBits(StrictFloatingPointExample.doubleThenHalve(x)),
                    Double.doubleToRawLongBits(StrictFloatingPointExample.doubleThenHalveStrict(x)), "x = " + x);
        }
    }

    /** Underflow is also exact: the smallest subnormal halved rounds to zero. */
    @Test
    void intermediateUnderflowGivesZero() {
        assertEquals(0.0, StrictFloatingPointExample.halveThenDouble());
    }

    /** Strict does not mean decimal: 0.1 + 0.2 is still not 0.3. */
    @Test
    void binaryFractionsStillRound() {
        assertEquals(0.30000000000000004, StrictFloatingPointExample.pointOnePlusPointTwo());
        assertNotEquals(0.3, StrictFloatingPointExample.pointOnePlusPointTwo());
    }
}
