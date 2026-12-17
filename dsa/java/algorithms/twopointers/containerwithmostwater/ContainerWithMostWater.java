package algorithms.twopointers.containerwithmostwater;

import java.util.List;

/**
 * Container with most water: pick two vertical lines that, with the x-axis, hold the most water.
 * Two pointers from both ends, always moving the shorter line. O(n) time, O(1) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class ContainerWithMostWater {

    private ContainerWithMostWater() {
        // static helpers only
    }

    /**
     * Largest {@code (j - i) * min(h[i], h[j])} over all pairs {@code i < j}. O(n).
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

    /**
     * Demo of the container with most water: start with the widest pair of lines and always
     * move the shorter one inward. Shows the classic example, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.twopointers.containerwithmostwater.ContainerWithMostWater}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Container with most water ==");
        List<Integer> heights = List.of(1, 8, 6, 2, 5, 4, 8, 3, 7);
        // Lines 1 and 8 (heights 8 and 7, width 7): area 7 * 7 = 49.
        System.out.println("maxArea(" + heights + ") -> " + maxArea(heights));
        System.out.println("maxArea([4, 3, 2, 1, 4]) -> " + maxArea(List.of(4, 3, 2, 1, 4)) + " (the two ends)");
        // Edge case: fewer than two lines hold no water.
        System.out.println("maxArea([5]) -> " + maxArea(List.of(5)) + ", maxArea([]) -> " + maxArea(List.of()));
        try {
            maxArea(null);
        } catch (NullPointerException e) {
            System.out.println("maxArea(null) -> error: NullPointerException (a list is required)");
        }
    }
}
