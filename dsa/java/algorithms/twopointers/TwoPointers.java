package algorithms.twopointers;

import java.util.ArrayList;
import java.util.List;

/**
 * The two-pointer technique: walk two indices through a sequence (usually from both ends
 * toward each other, or both forward at different speeds) so that each step discards
 * candidates that cannot be the answer. Turns many O(n^2) "check every pair" problems into
 * O(n).
 */
public final class TwoPointers {

    private TwoPointers() {
        // static helpers only
    }

    /**
     * Finds indices {@code i < j} with {@code sorted[i] + sorted[j] == target} in an ascending
     * list. O(n) time, O(1) space.
     *
     * <p>Why it works: if the sum is too small, {@code sorted[i]} cannot pair with anything at
     * or left of j (those are all {@code <= sorted[j]}), so i moves right; symmetrically, a sum
     * that is too big moves j left. No valid pair is ever skipped.
     *
     * @param sorted ascending values
     * @param target the sum to find
     * @return {@code [i, j]}, or an empty list if no pair exists
     */
    public static List<Integer> pairSum(List<Integer> sorted, int target) {
        int i = 0;
        int j = sorted.size() - 1;
        while (i < j) {
            long sum = (long) sorted.get(i) + sorted.get(j); // long: two large ints can overflow
            if (sum == target) {
                return List.of(i, j);
            }
            if (sum < target) {
                i++;
            } else {
                j--;
            }
        }
        return List.of();
    }

    /**
     * Returns a new list with consecutive duplicates removed from an ascending list (so every
     * value appears once). A slow "write" pointer trails a fast "read" pointer. O(n).
     *
     * @param sorted ascending values (not modified)
     * @param <T>    element type
     * @return a new ascending list of distinct values
     */
    public static <T extends Comparable<? super T>> List<T> removeDuplicates(List<T> sorted) {
        List<T> out = new ArrayList<>();
        for (T value : sorted) {
            // Sorted input means a duplicate can only equal the last value we kept.
            if (out.isEmpty() || out.get(out.size() - 1).compareTo(value) != 0) {
                out.add(value);
            }
        }
        return out;
    }

    /**
     * Whether {@code text} reads the same forwards and backwards, considering only ASCII
     * letters and digits and ignoring case. Pointers move inward from both ends, skipping
     * other characters. O(n) time, O(1) space.
     *
     * @param text any string
     * @return {@code true} for a palindrome (the empty string is one)
     */
    public static boolean isPalindrome(String text) {
        int i = 0;
        int j = text.length() - 1;
        while (i < j) {
            if (!isAsciiAlphanumeric(text.charAt(i))) {
                i++;
            } else if (!isAsciiAlphanumeric(text.charAt(j))) {
                j--;
            } else {
                if (Character.toLowerCase(text.charAt(i)) != Character.toLowerCase(text.charAt(j))) {
                    return false;
                }
                i++;
                j--;
            }
        }
        return true;
    }

    // Character.isLetterOrDigit would also accept non-ASCII letters such as 'é'.
    private static boolean isAsciiAlphanumeric(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /**
     * "Container with most water": choose two lines that, with the x-axis, hold the most
     * water, {@code (j - i) * min(h[i], h[j])}. O(n).
     *
     * <p>Start with the widest container. Moving the taller line inward can only shrink the
     * width without raising the limiting (shorter) height, so we always move the shorter one.
     *
     * @param heights non-negative line heights
     * @return the largest area, 0 if fewer than two lines
     */
    public static long maxArea(List<Integer> heights) {
        int i = 0;
        int j = heights.size() - 1;
        long best = 0;
        while (i < j) {
            int hi = heights.get(i);
            int hj = heights.get(j);
            best = Math.max(best, (long) (j - i) * Math.min(hi, hj));
            if (hi < hj) {
                i++;
            } else {
                j--;
            }
        }
        return best;
    }
}
