package unit.algorithms.math.gcdlcm;

import algorithms.math.gcdlcm.GcdLcm;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link GcdLcm}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GcdLcmTest {

    @Test
    void gcd() {
        assertEquals(6, GcdLcm.gcd(12, 18));
        assertEquals(6, GcdLcm.gcd(18, 12));
        assertEquals(1, GcdLcm.gcd(17, 5));
        assertEquals(7, GcdLcm.gcd(7, 7));
    }

    @Test
    void gcdWithZeroAndNegatives() {
        assertEquals(0, GcdLcm.gcd(0, 0));
        assertEquals(5, GcdLcm.gcd(0, -5));
        assertEquals(5, GcdLcm.gcd(-5, 0));
        assertEquals(6, GcdLcm.gcd(-12, 18));
        assertEquals(6, GcdLcm.gcd(-12, -18));
    }

    @Test
    void lcm() {
        assertEquals(36, GcdLcm.lcm(12, 18));
        assertEquals(36, GcdLcm.lcm(-12, 18));
        assertEquals(0, GcdLcm.lcm(0, 5));
        assertEquals(0, GcdLcm.lcm(0, 0));
        assertEquals(8_117_355_456L, GcdLcm.lcm(123456, 789012));
    }
}
