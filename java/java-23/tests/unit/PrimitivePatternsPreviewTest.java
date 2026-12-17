package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample.Reading;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PrimitivePatternsExample} (JEP 455, PREVIEW in Java 23). The interesting
 * inputs are the boundaries where a conversion stops being exact: 127/128 for byte, 2^24 + 1 for
 * float, fractions and out-of-range values for double to int.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PrimitivePatternsPreviewTest {

    /** byte holds -128..127: the pattern matches exactly up to the boundary. */
    @Test
    void byteBoundaries() {
        assertEquals("byte 127", PrimitivePatternsExample.narrowest(127));
        assertEquals("byte -128", PrimitivePatternsExample.narrowest(-128));
        assertEquals("short 128", PrimitivePatternsExample.narrowest(128));
    }

    /** Values beyond short fall through to int: no truncation like (short) 40000. */
    @Test
    void shortBoundaries() {
        assertEquals("short 32767", PrimitivePatternsExample.narrowest(32_767));
        assertEquals("int 32768", PrimitivePatternsExample.narrowest(32_768));
        assertEquals("int " + Integer.MIN_VALUE, PrimitivePatternsExample.narrowest(Integer.MIN_VALUE));
    }

    /** int to float is exact up to 2^24 and for larger values that happen to be even enough. */
    @Test
    void floatExactness() {
        assertTrue(PrimitivePatternsExample.fitsInFloat(16_777_216));
        assertFalse(PrimitivePatternsExample.fitsInFloat(16_777_217));
        assertTrue(PrimitivePatternsExample.fitsInFloat(1 << 30));       // a power of two is exact
    }

    /** double to int: whole numbers in range match; fractions, NaN and huge values do not. */
    @Test
    void doubleToIntExactness() {
        assertEquals("int -7", PrimitivePatternsExample.exactInt(-7.0));
        assertEquals("not an exact int: 0.1", PrimitivePatternsExample.exactInt(0.1));
        assertEquals("not an exact int: NaN", PrimitivePatternsExample.exactInt(Double.NaN));
        assertEquals("not an exact int: 2.147483648E9", PrimitivePatternsExample.exactInt(2_147_483_648.0));
    }

    /** -0.0 is not converted to int 0: the round trip would lose the sign. */
    @Test
    void negativeZeroIsNotAnExactInt() {
        assertEquals("not an exact int: -0.0", PrimitivePatternsExample.exactInt(-0.0));
    }

    /** switch on long: constants first, then the guard, then the unconditional pattern. */
    @Test
    void longSwitch() {
        assertEquals("zero (reserved)", PrimitivePatternsExample.classifyId(0));
        assertEquals("system id 1", PrimitivePatternsExample.classifyId(1));
        assertEquals("invalid (negative)", PrimitivePatternsExample.classifyId(Long.MIN_VALUE));
        assertEquals("user id " + Long.MAX_VALUE, PrimitivePatternsExample.classifyId(Long.MAX_VALUE));
    }

    /** switch on boolean is exhaustive with two constants. */
    @Test
    void booleanSwitch() {
        assertEquals("on", PrimitivePatternsExample.onOff(true));
        assertEquals("off", PrimitivePatternsExample.onOff(false));
    }

    /** switch on double with guards, including NaN and the infinities. */
    @Test
    void doubleSwitch() {
        assertEquals("no reading", PrimitivePatternsExample.temperature(Double.NaN));
        assertEquals("freezing", PrimitivePatternsExample.temperature(Double.NEGATIVE_INFINITY));
        assertEquals("mild", PrimitivePatternsExample.temperature(0.0));
        assertEquals("hot", PrimitivePatternsExample.temperature(25.0));
        assertEquals("hot", PrimitivePatternsExample.temperature(Double.POSITIVE_INFINITY));
    }

    /** Nested primitive pattern in a record pattern: Reading(int) vs Reading(double). */
    @Test
    void recordPatternWithNarrowerComponent() {
        assertEquals("whole 20", PrimitivePatternsExample.describe(new Reading(20.0)));
        assertEquals("fraction 20.25", PrimitivePatternsExample.describe(new Reading(20.25)));
        assertEquals("fraction 1.0E12", PrimitivePatternsExample.describe(new Reading(1e12))); // beyond int
    }
}
