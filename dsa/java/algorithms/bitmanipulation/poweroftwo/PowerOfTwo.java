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
}
