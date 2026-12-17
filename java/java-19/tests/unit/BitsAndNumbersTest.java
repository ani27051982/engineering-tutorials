package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java19.numerics.BitsAndNumbers;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for {@link BitsAndNumbers}: compress/expand, TAU, PRECISION, parallelMultiply.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BitsAndNumbersTest {

    @ParameterizedTest(name = "compress({0}, {1}) = {2}")
    @CsvSource({
        "0xCAFEBABE, 0xFF00FFF0, 0xCABAB",
        "0, 0xFFFF, 0",
        "0xFFFF, 0, 0",
        "0b1011, 0b1111, 0b1011"
    })
    void compressGathersMaskedBits(String value, String mask, String expected) {
        assertEquals(parse(expected),
                BitsAndNumbers.extractField(parse(value), parse(mask)));
    }

    private static int parse(String s) {
        if (s.startsWith("0b")) {
            return Integer.parseUnsignedInt(s.substring(2), 2);
        }
        return s.startsWith("0x") ? Integer.parseUnsignedInt(s.substring(2), 16) : Integer.parseInt(s);
    }

    @Test
    void expandIsTheInverseOfCompressUnderTheMask() {
        int mask = 0x0F0F_00F0;
        for (int value : new int[] {0, -1, 0x1234_5678, 0x8000_0001}) {
            assertEquals(value & mask, BitsAndNumbers.depositField(BitsAndNumbers.extractField(value, mask), mask));
        }
    }

    @Test
    void rgb565Packing() {
        assertEquals(0xF801, BitsAndNumbers.packRgb565(31, 0, 1));
        assertEquals(0x07E0, BitsAndNumbers.packRgb565(0, 63, 0));
    }

    @Test
    void tauIsTwoPi() {
        assertEquals(2 * Math.PI, Math.TAU);
        assertEquals(Math.TAU * 2.5, BitsAndNumbers.circumference(2.5));
    }

    @Test
    void precisionConstants() {
        assertEquals(53, Double.PRECISION);
        assertEquals(24, Float.PRECISION);
    }

    @Test
    void parallelMultiplyEqualsMultiply() {
        BigInteger a = BigInteger.TWO.pow(20_000).subtract(BigInteger.ONE);
        BigInteger b = BigInteger.TEN.pow(5_000).add(BigInteger.valueOf(7));
        assertEquals(a.multiply(b), a.parallelMultiply(b));
    }

    @Test
    void factorialOfSmallNumbers() {
        assertEquals(BigInteger.ONE, BitsAndNumbers.factorial(0));
        assertEquals(BigInteger.valueOf(3_628_800), BitsAndNumbers.factorial(10));
    }

    @Test
    void bigDecimalTwo() {
        assertEquals(new BigDecimal("2"), BigDecimal.TWO);
    }
}
