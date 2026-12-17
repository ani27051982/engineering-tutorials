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
}
