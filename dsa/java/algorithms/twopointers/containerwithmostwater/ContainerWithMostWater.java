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
}
