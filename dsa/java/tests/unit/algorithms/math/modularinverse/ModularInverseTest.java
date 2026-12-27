package unit.algorithms.math.modularinverse;

import algorithms.math.modularinverse.ModularInverse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link ModularInverse}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModularInverseTest {

    @Test
    void examples() {
        assertEquals(4, ModularInverse.modInverse(3, 11));
        assertEquals(1, ModularInverse.modInverse(1, 7));
        assertEquals(1, ModularInverse.modInverse(1, 2));
    }

    @Test
    void negativeAndLargeA() {
        assertEquals(7, ModularInverse.modInverse(-3, 11));
        assertEquals(4, ModularInverse.modInverse(3 + 11 * 1000, 11));
    }

    @Test
    void agreesWithBigIntegerAndIsInRange() {
        long m = 1_000_003;
        for (long a = 1; a < 2_000; a++) {
            long x = ModularInverse.modInverse(a, m);
            assertEquals(BigInteger.valueOf(a).modInverse(BigInteger.valueOf(m)).longValue(), x);
            assertEquals(1, a * x % m);
        }
    }

    @Test
    void rejectsWhenNoInverse() {
        assertThrows(IllegalArgumentException.class, () -> ModularInverse.modInverse(2, 4));
        assertThrows(IllegalArgumentException.class, () -> ModularInverse.modInverse(0, 7));
        assertThrows(IllegalArgumentException.class, () -> ModularInverse.modInverse(14, 7));
        assertThrows(IllegalArgumentException.class, () -> ModularInverse.modInverse(3, 1));
        assertThrows(IllegalArgumentException.class, () -> ModularInverse.modInverse(3, 0));
    }

    @Test
    @DisplayName("moduli near the top of the long range")
    void hugeModulus() {
        // (a % m) + m needs 64 bits plus one here, so normalising by adding m would wrap.
        long m = Long.MAX_VALUE;
        assertEquals(m - 1, ModularInverse.modInverse(m - 1, m)); // (-1) * (-1) = 1
        assertEquals(m - 1, ModularInverse.modInverse(-1, m));
        assertEquals(BigInteger.valueOf(5).modInverse(BigInteger.valueOf(m)).longValue(),
                ModularInverse.modInverse(5, m));
    }
}
