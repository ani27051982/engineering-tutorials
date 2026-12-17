package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java20.halfprecision.HalfPrecision;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for {@link HalfPrecision}: IEEE 754 binary16 encodings, rounding, overflow,
 * underflow and special values through {@code Float.floatToFloat16} / {@code float16ToFloat}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HalfPrecisionTest {

    @ParameterizedTest
    @CsvSource({"1.0, 3c00", "-2.0, c000", "0.5, 3800", "65504, 7bff", "0.0, 0000"})
    void knownEncodings(float value, String bits) {
        assertEquals(bits, HalfPrecision.bits(value));
    }

    @Test
    void exactlyRepresentableValuesRoundTrip() {
        for (float value : new float[] {1f, -2f, 0.5f, 0.25f, 1024f, HalfPrecision.MAX_HALF}) {
            assertEquals(value, HalfPrecision.roundTrip(value));
        }
    }

    @Test
    void otherValuesAreRoundedToTheNearestHalf() {
        // 0.1 has no exact binary form; FP16 keeps about 3 significant digits.
        assertEquals(0.099975586f, HalfPrecision.roundTrip(0.1f));
    }

    @Test
    void tiesRoundToEven() {
        // Above 2048 FP16 values are 2 apart: 2049 and 2051 are exact ties.
        assertEquals(2048f, HalfPrecision.roundTrip(2049f));
        assertEquals(2052f, HalfPrecision.roundTrip(2051f));
    }

    @Test
    void overflowAndUnderflow() {
        assertEquals(Float.POSITIVE_INFINITY, HalfPrecision.roundTrip(70000f));
        assertEquals(Float.NEGATIVE_INFINITY, HalfPrecision.roundTrip(-70000f));
        assertEquals(0f, HalfPrecision.roundTrip(1e-8f));
    }

    @Test
    void specialValues() {
        assertTrue(Float.isNaN(HalfPrecision.roundTrip(Float.NaN)));
        assertEquals("8000", HalfPrecision.bits(-0.0f));
        assertEquals("7c00", HalfPrecision.bits(Float.POSITIVE_INFINITY));
    }

    @Test
    void packAndUnpackArrays() {
        float[] weights = {0.25f, -1.5f, 100f};
        assertArrayEquals(weights, HalfPrecision.unpack(HalfPrecision.pack(weights)));
        assertEquals(0, HalfPrecision.pack(new float[0]).length);
    }
}
