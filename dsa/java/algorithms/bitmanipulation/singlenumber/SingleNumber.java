package algorithms.bitmanipulation.singlenumber;

import java.util.Arrays;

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

    /**
     * Demo of the single-number XOR trick: XOR-ing everything cancels each pair ({@code x ^ x =
     * 0}) and leaves the value without a partner, in O(n) time and O(1) space. Shows negatives,
     * an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.bitmanipulation.singlenumber.SingleNumber}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Single number ==");
        int[] nums = {4, 1, 2, 1, 2};
        System.out.println("singleNumber(" + Arrays.toString(nums) + ") -> " + singleNumber(nums));
        // XOR is commutative and associative, so the order of the pairs does not matter.
        int[] mixed = {-3, 7, 7, 9, -3};
        System.out.println("singleNumber(" + Arrays.toString(mixed) + ") -> " + singleNumber(mixed));
        // Edge case: one element is its own answer.
        System.out.println("singleNumber([42]) -> " + singleNumber(new int[] {42}));
        try {
            singleNumber(new int[0]);
        } catch (IllegalArgumentException e) {
            System.out.println("singleNumber([]) -> error: " + e.getMessage());
        }
    }
}
