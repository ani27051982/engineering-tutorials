package algorithms.bitmanipulation.singlenumber;

/**
 * Single number: when every value appears twice except one, XOR of everything is the lonely
 * value. O(n) time, O(1) extra space.
 *
 * @author Animesh Kumar Dubey
 */
public final class SingleNumber {

    private SingleNumber() {
        // static helpers only
    }

    /**
     * The value that appears once when every other value appears exactly twice.
     *
     * <p>XOR is associative and commutative, {@code x ^ x = 0} and {@code x ^ 0 = x}; so XOR-ing
     * all values cancels every pair, in any order, and leaves the single one. Works for
     * negatives too (it is bitwise). The accumulator starts at 0, the identity of XOR. The
     * precondition is NOT checked: on other inputs the result is just the XOR of all values.
     * O(n) time, O(1) extra space (a hash set would need O(n)).
     *
     * @param nums the values, non-empty
     * @return the value without a partner
     * @throws IllegalArgumentException if {@code nums} is empty
     */
    public static int singleNumber(int[] nums) {
        if (nums.length == 0) {
            throw new IllegalArgumentException("nums must not be empty");
        }
        int acc = 0;
        for (int x : nums) {
            acc ^= x;
        }
        return acc;
    }
}
