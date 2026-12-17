package algorithms.bitmanipulation.poweroftwo;

/**
 * Power-of-two test in O(1): a positive number is a power of two exactly when it has a single
 * set bit, i.e. when {@code n & (n - 1) == 0}.
 *
 * @author Animesh Kumar Dubey
 */
public final class PowerOfTwo {

    private PowerOfTwo() {
        // static helpers only
    }

    /**
     * True when {@code n} is 1, 2, 4, 8, ... (that is, {@code 2^k} for some {@code k >= 0}).
     *
     * <p>{@code n & (n - 1)} clears the lowest set bit, so it is 0 exactly when at most one bit
     * was set. The {@code n > 0} test comes first: 0 has no set bit (and would pass the bit
     * test), and negatives such as {@code -2^31} are never powers of two. The parentheses
     * matter: in Java {@code ==} binds tighter than {@code &}. O(1) time and space.
     *
     * @param n any value (the shared fixtures use 32-bit signed inputs)
     * @return whether {@code n} is a power of two
     */
    public static boolean isPowerOfTwo(long n) {
        return n > 0 && (n & (n - 1)) == 0;
    }

    /**
     * Demo of the power-of-two test {@code n > 0 && (n & (n - 1)) == 0}: a power of two has
     * exactly one set bit, and subtracting 1 turns it into all the bits below. Shows several
     * values, the edge cases 0 and negatives, and the largest long power of two.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.bitmanipulation.poweroftwo.PowerOfTwo}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Power of two ==");
        for (long n : new long[] {1, 2, 6, 64, 96, 1024}) {
            System.out.println("isPowerOfTwo(" + n + " = 0b" + Long.toBinaryString(n) + ") -> " + isPowerOfTwo(n));
        }
        System.out.println("isPowerOfTwo(2^62) -> " + isPowerOfTwo(1L << 62));
        // Edge cases: 0 & (0 - 1) is 0 too, which is why the n > 0 check is needed; and
        // Long.MIN_VALUE has a single set bit but is negative.
        System.out.println("isPowerOfTwo(0) -> " + isPowerOfTwo(0) + ", isPowerOfTwo(-8) -> " + isPowerOfTwo(-8) + ", isPowerOfTwo(Long.MIN_VALUE) -> " + isPowerOfTwo(Long.MIN_VALUE));
        // This test has no error path: every long is a valid input and gets a yes or a no.
    }
}
