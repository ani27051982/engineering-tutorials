package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java18.mathdivision.CeilingDivision;
import java.math.BigInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for {@link CeilingDivision}: the Java 18 division helpers in {@link Math}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CeilingDivisionTest {

    @ParameterizedTest(name = "ceilDiv({0}, {1}) = {2}, ceilMod = {3}")
    @CsvSource({
        "7, 2, 4, -1",
        "-7, 2, -3, -1",
        "7, -2, -3, 1",
        "-7, -2, 4, 1",
        "6, 3, 2, 0",
        "0, 5, 0, 0"
    })
    void ceilDivAndCeilModAreConsistent(int x, int y, int quotient, int remainder) {
        assertEquals(quotient, Math.ceilDiv(x, y));
        assertEquals(remainder, Math.ceilMod(x, y));
        // The defining identity of the pair.
        assertEquals(x, Math.ceilDiv(x, y) * y + Math.ceilMod(x, y));
    }

    @Test
    void pagesNeededRoundsUp() {
        assertEquals(4, CeilingDivision.pagesNeeded(31, 10));
        assertEquals(3, CeilingDivision.pagesNeeded(30, 10));
        assertEquals(0, CeilingDivision.pagesNeeded(0, 10));
    }

    @Test
    void pagesNeededDoesNotOverflowNearMaxValue() {
        assertEquals(214_748_365, CeilingDivision.pagesNeeded(Integer.MAX_VALUE, 10));
        // ...while the classic idiom wraps around to a negative number.
        assertEquals(-214_748_364, CeilingDivision.pagesNeededOldIdiom(Integer.MAX_VALUE, 10));
    }

    @Test
    void pagesNeededRejectsNonPositivePageSize() {
        assertThrows(IllegalArgumentException.class, () -> CeilingDivision.pagesNeeded(10, 0));
    }

    @Test
    void ceilDivByZeroThrows() {
        assertThrows(ArithmeticException.class, () -> Math.ceilDiv(1, 0));
    }

    @Test
    void divideExactThrowsOnTheOverflowCase() {
        assertThrows(ArithmeticException.class, () -> CeilingDivision.divideExact(Integer.MIN_VALUE, -1));
        assertEquals(-3, CeilingDivision.divideExact(-7, 2));
    }

    @Test
    void ceilDivExactThrowsOnLongOverflow() {
        assertThrows(ArithmeticException.class, () -> CeilingDivision.ceilDivExact(Long.MIN_VALUE, -1));
        assertEquals(4, CeilingDivision.ceilDivExact(10, 3));
    }

    @Test
    void floorDivExactThrowsOnOverflow() {
        assertThrows(ArithmeticException.class, () -> Math.floorDivExact(Integer.MIN_VALUE, -1));
    }

    @Test
    void unsignedMultiplyHighMatchesBigInteger() {
        long a = 0xFEDC_BA98_7654_3210L;
        long b = 0x0123_4567_89AB_CDEFL;
        BigInteger product = new BigInteger(Long.toUnsignedString(a)).multiply(new BigInteger(Long.toUnsignedString(b)));
        assertEquals(product.shiftRight(64).longValue(), CeilingDivision.unsignedHigh(a, b));
    }

    @Test
    void stringFormatOfComparisonIsStable() {
        assertEquals(" -7 /  2: truncate  -3, floorDiv  -4, ceilDiv  -3, ceilMod  -1", CeilingDivision.compare(-7, 2));
    }
}
