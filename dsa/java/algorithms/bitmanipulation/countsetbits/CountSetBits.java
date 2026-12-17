package algorithms.bitmanipulation.countsetbits;

/**
 * Counting the 1 bits of a number (population count) with Kernighan's trick: {@code n & (n - 1)}
 * clears the lowest set bit. O(number of set bits) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class CountSetBits {

    private CountSetBits() {
        // static helpers only
    }

    /**
     * Number of 1 bits in {@code n}, for {@code 0 <= n < 2^31}.
     *
     * <p>{@code n - 1} flips the lowest set bit to 0 and every 0 below it to 1, so
     * {@code n & (n - 1)} is {@code n} without its lowest set bit. Repeat until 0 and count the
     * steps: the loop runs once per set bit, not once per bit position. The range is checked
     * first, which also keeps negative numbers (whose two's-complement form has many 1 bits)
     * out. O(set bits) time, at most 31 iterations; O(1) space. In real code use
     * {@link Integer#bitCount(int)}, which compiles to a single CPU instruction.
     *
     * @param n a value in {@code [0, 2^31)}; {@code long} so out-of-range inputs can be rejected
     * @return how many bits of {@code n} are 1
     * @throws IllegalArgumentException if {@code n < 0} or {@code n >= 2^31}
     */
    public static int countSetBits(long n) {
        if (n < 0 || n >= (1L << 31)) {
            throw new IllegalArgumentException("n must be in [0, 2^31), got " + n);
        }
        int count = 0;
        while (n != 0) {
            n &= n - 1; // clear the lowest set bit
            count++;
        }
        return count;
    }

    /**
     * Demo of counting set bits with Kernighan's trick ({@code n & (n - 1)} clears the lowest
     * 1 bit, so the loop runs once per set bit). Shows a few values in binary, an edge case and
     * a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.bitmanipulation.countsetbits.CountSetBits}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Count set bits ==");
        for (long n : new long[] {5, 7, 8, 255, 1023}) {
            System.out.println("countSetBits(" + n + " = 0b" + Long.toBinaryString(n) + ") -> " + countSetBits(n));
        }
        System.out.println("countSetBits(2^31 - 1) -> " + countSetBits(Integer.MAX_VALUE) + " (the largest accepted value)");
        // Edge case: zero has no set bits, so the loop never runs.
        System.out.println("countSetBits(0) -> " + countSetBits(0));
        try {
            countSetBits(-1);
        } catch (IllegalArgumentException e) {
            System.out.println("countSetBits(-1) -> error: " + e.getMessage());
        }
    }
}
