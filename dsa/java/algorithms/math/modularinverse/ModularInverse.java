package algorithms.math.modularinverse;

/**
 * Modular multiplicative inverse via the extended Euclidean algorithm: the {@code x} with
 * {@code a * x = 1 (mod m)}. O(log m) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class ModularInverse {

    private ModularInverse() {
        // static helpers only
    }

    /**
     * The inverse of {@code a} modulo {@code m}: the unique {@code x} in {@code [1, m)} with
     * {@code a * x mod m == 1}. It exists exactly when {@code gcd(a, m) == 1}.
     *
     * <p>Reduce {@code a} into {@code [0, m)} first (so negative {@code a} works). Run Euclid on
     * {@code (a, m)} while tracking, for each remainder {@code r}, a coefficient {@code s} with
     * {@code r = s * a (mod m)}. When the remainder reaches {@code gcd = 1}, its coefficient is
     * the inverse; it may be negative, so it is normalised into {@code [0, m)} at the end.
     * O(log m) time, O(1) space. (When {@code m} is prime, {@code a^(m-2) mod m} by fast power
     * also works.)
     *
     * @param a any value
     * @param m the modulus, {@code >= 2}
     * @return the inverse in {@code [1, m)}
     * @throws IllegalArgumentException if {@code m < 2} or {@code gcd(a, m) != 1} (no inverse,
     *                                  including {@code a = 0 (mod m)})
     */
    public static long modInverse(long a, long m) {
        if (m < 2) {
            throw new IllegalArgumentException("modulus must be >= 2, got " + m);
        }
        long oldR = Math.floorMod(a, m); // in [0, m); (a % m) + m could overflow for a large m
        long r = m;
        long oldS = 1; // oldR = oldS * a (mod m)
        long s = 0;    // r    = s    * a (mod m)
        while (r != 0) {
            long q = oldR / r;
            long nextR = oldR - q * r;
            oldR = r;
            r = nextR;
            long nextS = oldS - q * s;
            oldS = s;
            s = nextS;
        }
        if (oldR != 1) {
            throw new IllegalArgumentException(a + " has no inverse modulo " + m + " (gcd is " + oldR + ")");
        }
        return Math.floorMod(oldS, m);
    }

    /**
     * Demo of the modular inverse by the extended Euclidean algorithm: a few inverses checked by
     * multiplying back, a negative input, an edge case and a caught error when no inverse
     * exists.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.math.modularinverse.ModularInverse}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Modular inverse ==");
        for (long[] am : new long[][] {{3, 11}, {10, 17}, {7, 26}}) {
            long x = modInverse(am[0], am[1]);
            System.out.println("modInverse(" + am[0] + ", " + am[1] + ") -> " + x + " (check: " + am[0] + " * " + x + " mod " + am[1] + " = " + (am[0] * x % am[1]) + ")");
        }
        // Negative a is reduced into [0, m) first: -3 = 8 (mod 11).
        System.out.println("modInverse(-3, 11) -> " + modInverse(-3, 11));
        // Edge case: modulo 2, 1 is its own inverse.
        System.out.println("modInverse(1, 2) -> " + modInverse(1, 2));
        try {
            modInverse(6, 9);
        } catch (IllegalArgumentException e) {
            System.out.println("modInverse(6, 9) -> error: " + e.getMessage());
        }
    }
}
