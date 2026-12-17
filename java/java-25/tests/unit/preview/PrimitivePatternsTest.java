package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java25.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java25.preview.primitivepatterns.PrimitivePatternsExample.JsonNumber;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for {@link PrimitivePatternsExample} (JEP 507, PREVIEW in Java 25): exactness at the
 * boundaries is the whole point, so the tests probe them.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PrimitivePatternsTest {

    @ParameterizedTest
    @CsvSource({"127, byte 127", "-128, byte -128", "128, not a byte", "-129, not a byte", "0, byte 0"})
    void intToByteIsExactOnlyInRange(int value, String expected) {
        assertEquals(expected, PrimitivePatternsExample.asByte(value));
    }

    @Test
    void doubleToIntExactness() {
        assertEquals("int -7", PrimitivePatternsExample.asInt(-7.0));
        assertEquals("not an int", PrimitivePatternsExample.asInt(Double.NaN));
        assertEquals("not an int", PrimitivePatternsExample.asInt(Double.POSITIVE_INFINITY));
        assertEquals("not an int", PrimitivePatternsExample.asInt(-0.0)); // -0.0 would lose its sign
        assertEquals("int 2147483647", PrimitivePatternsExample.asInt(2147483647.0));
        assertEquals("not an int", PrimitivePatternsExample.asInt(2147483648.0));
    }

    @Test
    void switchOnLong() {
        assertEquals("empty", PrimitivePatternsExample.describeSize(0));
        assertEquals("one byte", PrimitivePatternsExample.describeSize(1));
        assertEquals("1023 bytes", PrimitivePatternsExample.describeSize(1023));
        assertEquals("1 KiB", PrimitivePatternsExample.describeSize(1024));
        assertEquals("-5 bytes", PrimitivePatternsExample.describeSize(-5)); // guard n < 1024 holds
    }

    @Test
    void switchOnBoolean() {
        assertEquals("on", PrimitivePatternsExample.onOff(true));
        assertEquals("off", PrimitivePatternsExample.onOff(false));
    }

    @Test
    void recordComponentConvertsExactly() {
        assertEquals("integer 3", PrimitivePatternsExample.jsonKind(new JsonNumber(3.0)));
        assertEquals("decimal 3.1", PrimitivePatternsExample.jsonKind(new JsonNumber(3.1)));
        assertEquals("decimal 1.0E20", PrimitivePatternsExample.jsonKind(new JsonNumber(1e20)));
    }
}
