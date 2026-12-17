package algorithms.math.sieve;

import java.util.ArrayList;
import java.util.List;

/**
 * Sieve of Eratosthenes: all primes up to n by crossing out multiples. O(n log log n) time,
 * O(n) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class Sieve {

    private Sieve() {
        // static helpers only
    }

    /**
     * All primes {@code <= n}, ascending.
     *
     * <p>Start with every number from 2 marked prime. For each {@code p} with
     * {@code p * p <= n} that is still marked, cross out {@code p*p, p*p + p, ...}: smaller
     * multiples {@code k*p} with {@code k < p} were already crossed out by {@code k}'s prime
     * factors. Whatever is still marked is prime. {@code n} itself is included. The sum
     * {@code n/2 + n/3 + n/5 + ...} over primes is O(n log log n); the boolean array is O(n).
     * {@code n < 2} returns {@code []} before allocating anything.
     *
     * @param n the upper bound (inclusive); any value
     * @return the primes up to {@code n}
     */
    public static List<Integer> sieve(int n) {
        List<Integer> primes = new ArrayList<>();
        if (n < 2) {
            return primes;
        }
        boolean[] composite = new boolean[n + 1];
        for (long p = 2; p * p <= n; p++) { // long: p * p must not overflow near Integer.MAX_VALUE
            if (!composite[(int) p]) {
                for (long q = p * p; q <= n; q += p) {
                    composite[(int) q] = true;
                }
            }
        }
        for (int i = 2; i <= n; i++) {
            if (!composite[i]) {
                primes.add(i);
            }
        }
        return primes;
    }

    /**
     * Demo of the sieve of Eratosthenes: the primes up to 50, a count up to one million, the
     * edge cases below 2 (there is no error path: every n is accepted).
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.math.sieve.Sieve}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Sieve of Eratosthenes ==");
        // Crossing out starts at p * p: smaller multiples were already crossed out by smaller primes.
        System.out.println("sieve(50) -> " + sieve(50));
        System.out.println("sieve(1_000_000).size() -> " + sieve(1_000_000).size() + " primes");
        System.out.println("sieve(13) -> " + sieve(13) + " (n itself is included)");
        // Edge cases: there are no primes below 2, and negative bounds simply give none.
        System.out.println("sieve(1) -> " + sieve(1) + ", sieve(-5) -> " + sieve(-5));
    }
}
