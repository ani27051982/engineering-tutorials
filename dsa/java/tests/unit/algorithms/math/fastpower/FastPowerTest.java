package unit.algorithms.math.fastpower;

import algorithms.math.fastpower.FastPower;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link FastPower}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FastPowerTest {

    @Test
    void examples() {
        assertEquals(24, FastPower.fastPower(2, 10, 1000));
        assertEquals(1, FastPower.fastPower(0, 0, 7));
        assertEquals(0, FastPower.fastPower(0, 5, 7));
        assertEquals(0, FastPower.fastPower(5, 3, 1));
        assertEquals(0, FastPower.fastPower(5, 0, 1));
    }

    @Test
    void negativeBaseIsNormalised() {
        assertEquals(2, FastPower.fastPower(-2, 3, 5));
        assertEquals(4, FastPower.fastPower(-2, 2, 5));
    }

    @Test
    void largestModulusAndExponent() {
        long mod = FastPower.MAX_MOD;
        long expected = BigInteger.valueOf(Integer.MAX_VALUE).modPow(BigInteger.valueOf(Integer.MAX_VALUE), BigInteger.valueOf(mod)).longValue();
        assertEquals(expected, FastPower.fastPower(Integer.MAX_VALUE, Integer.MAX_VALUE, mod));
    }

    @Test
    void agreesWithBigInteger() {
        Random random = new Random(23);
        for (int i = 0; i < 500; i++) {
            long base = random.nextInt();
            long exp = random.nextInt(Integer.MAX_VALUE);
            long mod = 1 + random.nextInt((int) FastPower.MAX_MOD);
            long expected = BigInteger.valueOf(base).modPow(BigInteger.valueOf(exp), BigInteger.valueOf(mod)).longValue();
            assertEquals(expected, FastPower.fastPower(base, exp, mod));
        }
    }

    @Test
    void rejectsBadArguments() {
        assertThrows(IllegalArgumentException.class, () -> FastPower.fastPower(2, -1, 5));
        assertThrows(IllegalArgumentException.class, () -> FastPower.fastPower(2, 3, 0));
        assertThrows(IllegalArgumentException.class, () -> FastPower.fastPower(2, 3, FastPower.MAX_MOD + 1));
    }
}
