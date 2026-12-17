package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.mathclamp.MathClampExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MathClampExample} and {@link Math#clamp}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MathClampExampleTest {

    /** Values below, inside and above the range, including the extremes of int. */
    @Test
    void clampsBelowInsideAndAbove() {
        assertEquals(0, MathClampExample.toPercent(-1));
        assertEquals(0, MathClampExample.toPercent(0));
        assertEquals(55, MathClampExample.toPercent(55));
        assertEquals(100, MathClampExample.toPercent(100));
        assertEquals(100, MathClampExample.toPercent(Integer.MAX_VALUE));
    }

    /** clamp(long, int, int) returns an int without the wrap-around of a cast. */
    @Test
    void longNarrowsWithoutWrapping() {
        assertEquals(Integer.MAX_VALUE, MathClampExample.saturatingToInt(Long.MAX_VALUE));
        assertEquals(Integer.MIN_VALUE, MathClampExample.saturatingToInt(Long.MIN_VALUE));
        assertEquals(-7, MathClampExample.saturatingToInt(-7));
    }

    /** The double overload clamps infinity to the upper bound. */
    @Test
    void doubleClamp() {
        assertEquals(0.5, MathClampExample.opacity(0.5));
        assertEquals(1.0, MathClampExample.opacity(Double.POSITIVE_INFINITY));
    }

    /** Error path: min > max, or a NaN bound, is an IllegalArgumentException. */
    @Test
    void minGreaterThanMaxIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> Math.clamp(1L, 5L, 2L));
        assertThrows(IllegalArgumentException.class, () -> Math.clamp(1.0, Double.NaN, 2.0));
    }
}
