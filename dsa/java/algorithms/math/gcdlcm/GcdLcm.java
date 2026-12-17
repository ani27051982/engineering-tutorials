package algorithms.math.gcdlcm;

/**
 * Greatest common divisor by Euclid's algorithm, and least common multiple from it.
 * O(log min(|a|, |b|)) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class GcdLcm {

    private GcdLcm() {
        // static helpers only
    }

    /**
     * Greatest common divisor, always {@code >= 0}; {@code gcd(0, 0) = 0} and
     * {@code gcd(a, 0) = |a|}.
     *
     * <p>Euclid: {@code gcd(a, b) = gcd(b, a mod b)}, because any common divisor of {@code a} and
     * {@code b} also divides {@code a - q*b}. Working on absolute values keeps the result
     * non-negative (Java's {@code %} takes the sign of the dividend). The remainders shrink at
     * least as fast as Fibonacci numbers, so O(log min(|a|, |b|)) steps.
     *
     * @param a any value with {@code |a| <= Long.MAX_VALUE} (not {@code Long.MIN_VALUE})
     * @param b any value with {@code |b| <= Long.MAX_VALUE} (not {@code Long.MIN_VALUE})
     * @return the greatest common divisor
     */
    public static long gcd(long a, long b) {
        a = Math.abs(a);
        b = Math.abs(b);
        while (b != 0) {
            long r = a % b;
            a = b;
            b = r;
        }
        return a;
    }

    /**
     * Least common multiple, always {@code >= 0}; 0 when either argument is 0.
     *
     * <p>{@code lcm(a, b) = |a| / gcd(a, b) * |b|}: dividing FIRST keeps the intermediate value
     * no larger than the result ({@code |a| * |b|} first can overflow even when the lcm fits).
     * The zero check comes first, which also avoids dividing by {@code gcd(0, 0) = 0}.
     * O(log min(|a|, |b|)) time.
     *
     * @param a any value (not {@code Long.MIN_VALUE})
     * @param b any value (not {@code Long.MIN_VALUE})
     * @return the least common multiple (overflows silently if it exceeds {@code Long.MAX_VALUE})
     */
    public static long lcm(long a, long b) {
        if (a == 0 || b == 0) {
            return 0;
        }
        return Math.abs(a) / gcd(a, b) * Math.abs(b);
    }

    /**
     * Demo of Euclid's gcd and the lcm built from it: a few pairs, negative inputs, zeros, and
     * the overflow-safe order of operations in lcm. These functions have no error path; the last
     * line shows the documented silent overflow instead.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.math.gcdlcm.GcdLcm}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== GCD and LCM ==");
        // gcd(48, 18) = gcd(18, 12) = gcd(12, 6) = gcd(6, 0) = 6.
        System.out.println("gcd(48, 18) -> " + gcd(48, 18) + ", lcm(48, 18) -> " + lcm(48, 18));
        System.out.println("gcd(17, 5) -> " + gcd(17, 5) + " (coprime), lcm(4, 6) -> " + lcm(4, 6));
        System.out.println("gcd(-12, 8) -> " + gcd(-12, 8) + ", lcm(-4, 6) -> " + lcm(-4, 6) + " (results are never negative)");
        // Edge cases: gcd(a, 0) = |a|, gcd(0, 0) = 0, and lcm with a 0 is 0.
        System.out.println("gcd(7, 0) -> " + gcd(7, 0) + ", gcd(0, 0) -> " + gcd(0, 0) + ", lcm(0, 5) -> " + lcm(0, 5));
        // Dividing by the gcd BEFORE multiplying keeps the intermediate value small.
        long big = 3_000_000_000L;
        System.out.println("lcm(3e9, 6e9) -> " + lcm(big, 2 * big) + " (3e9 * 6e9 would overflow a long first)");
        System.out.println("lcm(Long.MAX_VALUE, 2) -> " + lcm(Long.MAX_VALUE, 2) + " (too big for a long: overflows silently, as documented)");
    }
}
