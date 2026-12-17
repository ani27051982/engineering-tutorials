package algorithms.greedy.activityselection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Activity selection: the largest set of mutually compatible activities, chosen greedily by
 * earliest finish time. O(n log n) time, O(n) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class ActivitySelection {

    private ActivitySelection() {
        // static helpers only
    }

    /**
     * Picks a maximum set of non-overlapping activities.
     *
     * <p>Greedy choice: among the activities still compatible, take the one that finishes
     * first. Exchange argument: any optimal schedule can swap its first activity for the
     * earliest-finishing one without losing compatibility, so this choice is always safe.
     *
     * <p>Activities are ordered by {@code (finish, start, original index)}; the extra keys only
     * fix which of several equally good answers is returned. An activity is compatible when its
     * start is {@code >=} the finish of the last one taken, so touching activities
     * ({@code [1, 3]} then {@code [3, 5]}) are both chosen. Zero-length and negative times are
     * fine. O(n log n) time for the sort, O(n) space.
     *
     * @param activities rows {@code {start, finish}} (not modified)
     * @return the ORIGINAL indices (0-based) of the chosen activities, in pick order (that is,
     *         by increasing finish time); empty for no activities
     * @throws IllegalArgumentException if a row does not have two values or {@code start > finish}
     */
    public static List<Integer> activitySelection(int[][] activities) {
        for (int[] a : activities) {
            if (a.length != 2) {
                throw new IllegalArgumentException("each activity is {start, finish}");
            }
            if (a[0] > a[1]) {
                throw new IllegalArgumentException("start " + a[0] + " is after finish " + a[1]);
            }
        }
        Integer[] order = IntStream.range(0, activities.length).boxed().toArray(Integer[]::new);
        Arrays.sort(order, Comparator
                .<Integer>comparingInt(i -> activities[i][1])
                .thenComparingInt(i -> activities[i][0])
                .thenComparingInt(i -> i));
        List<Integer> chosen = new ArrayList<>();
        long lastFinish = Long.MIN_VALUE; // below every int, so the first activity is always taken
        for (int i : order) {
            if (activities[i][0] >= lastFinish) {
                chosen.add(i);
                lastFinish = activities[i][1];
            }
        }
        return chosen;
    }
}
