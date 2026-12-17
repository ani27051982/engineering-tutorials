package algorithms.math.fastpower;

/**
 * Fast modular exponentiation (square-and-multiply): {@code base^exp mod m} in O(log exp)
 * multiplications instead of {@code exp}.
 *
 * @author Animesh Kumar Dubey
 */
public final class FastPower {

    /**
     * Largest accepted modulus. It keeps {@code (mod - 1)^2 < 2^53}, so every product is exact in
     * the languages that compute with doubles (R, JavaScript); Java's {@code long} would allow
     * up to about 3·10^9, but all languages of this repo share one contract.
     */
    public static final long MAX_MOD = 94_906_265L;

    private FastPower() {
        // static helpers only
    }

    /**
     * {@code base^exp mod mod}, in {@code [0, mod)}.
     *
     * <p>Read {@code exp} in binary: {@code base^13 = base^8 * base^4 * base^1}. Keep
     * {@code b = base^(2^i) mod m} by squaring, and multiply it into the result whenever bit
     * {@code i} of {@code exp} is set. Reducing mod {@code m} after every product keeps the
     * numbers small. A negative base is first normalised with {@code ((base % m) + m) % m}
     * (Java's {@code %} can be negative). {@code exp = 0} gives {@code 1 % m}, so
     * {@code 0^0 = 1} and anything mod 1 is 0. O(log exp) time, O(1) space.
     *
     * @param base any value with {@code |base| < 2^31}
     * @param exp  the exponent, {@code 0 <= exp < 2^31}
     * @param mod  the modulus, {@code 1 <= mod <= MAX_MOD}
     * @return {@code base^exp mod mod}
     * @throws IllegalArgumentException if {@code exp < 0}, {@code mod < 1} or {@code mod > MAX_MOD}
     */
    public static long fastPower(long base, long exp, long mod) {
        if (exp < 0 || mod < 1 || mod > MAX_MOD) {
            throw new IllegalArgumentException("need exp >= 0 and 1 <= mod <= " + MAX_MOD);
        }
        long result = 1 % mod;
        long b = ((base % mod) + mod) % mod;
        while (exp > 0) {
            if ((exp & 1) == 1) {
                result = result * b % mod;
            }
            b = b * b % mod;
            exp >>= 1;
        }
        return result;
    }

    /**
     * Demo of fast modular exponentiation by repeated squaring: O(log exp) multiplications
     * instead of exp. Shows a small case, a huge exponent, Fermat's little theorem, edge cases
     * and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.math.fastpower.FastPower}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Fast power ==");
        // 3^13: 13 = 0b1101, so multiply in 3^1, 3^4 and 3^8 while squaring the base.
        System.out.println("fastPower(3, 13, 1000) -> " + fastPower(3, 13, 1000) + " (3^13 = 1594323)");
        System.out.println("fastPower(2, 10^18, 1_000_007) -> " + fastPower(2, 1_000_000_000_000_000_000L, 1_000_007) + " (about 60 squarings)");
        // For prime p and a not divisible by p: a^(p-1) = 1 (mod p).
        System.out.println("fastPower(7, 96, 97) -> " + fastPower(7, 96, 97) + " (Fermat: 97 is prime)");
        // Edge cases: anything^0 is 1, and everything mod 1 is 0.
        System.out.println("fastPower(5, 0, 13) -> " + fastPower(5, 0, 13) + ", fastPower(5, 3, 1) -> " + fastPower(5, 3, 1));
        System.out.println("fastPower(-2, 3, 5) -> " + fastPower(-2, 3, 5) + " (-8 mod 5, never negative)");
        try {
            fastPower(2, 10, MAX_MOD + 1);
        } catch (IllegalArgumentException e) {
            System.out.println("fastPower(mod = MAX_MOD + 1) -> error: " + e.getMessage());
        }
    }
}
