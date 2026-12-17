package unit.algorithms.math.sieve;

import algorithms.math.sieve.Sieve;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link Sieve}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SieveTest {

    @Test
    void smallN() {
        assertEquals(List.of(), Sieve.sieve(-5));
        assertEquals(List.of(), Sieve.sieve(0));
        assertEquals(List.of(), Sieve.sieve(1));
        assertEquals(List.of(2), Sieve.sieve(2));
        assertEquals(List.of(2, 3, 5, 7), Sieve.sieve(10));
    }

    @Test
    void nItselfIsIncluded() {
        List<Integer> primes = Sieve.sieve(97);
        assertEquals(25, primes.size());
        assertEquals(97, primes.get(primes.size() - 1));
    }

    @Test
    void agreesWithTrialDivision() {
        List<Integer> primes = Sieve.sieve(5_000);
        int index = 0;
        for (int n = 2; n <= 5_000; n++) {
            boolean prime = true;
            for (int d = 2; d * d <= n; d++) {
                if (n % d == 0) {
                    prime = false;
                    break;
                }
            }
            if (prime) {
                assertEquals(n, primes.get(index++));
            }
        }
        assertEquals(index, primes.size());
    }
}
