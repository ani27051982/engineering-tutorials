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

    /**
     * Demo of activity selection: the greedy "earliest finish first" picks the most
     * non-overlapping activities; touching activities are compatible. Ends with an edge case and
     * a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.greedy.activityselection.ActivitySelection}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Activity selection ==");
        int[][] activities = {{1, 4}, {3, 5}, {0, 6}, {5, 7}, {3, 9}, {5, 9}, {6, 10}, {8, 11}, {8, 12}, {2, 14}, {12, 16}};
        System.out.println("activities {start, finish} " + Arrays.deepToString(activities));
        // Finishing first leaves the most time for the rest; the result lists ORIGINAL indices.
        System.out.println("activitySelection -> indices " + activitySelection(activities));
        // [1, 3] then [3, 5]: a start equal to the last finish is allowed.
        System.out.println("activitySelection([[1, 3], [3, 5], [2, 4]]) -> " + activitySelection(new int[][] {{1, 3}, {3, 5}, {2, 4}}));
        // Edge case: nothing to schedule.
        System.out.println("activitySelection([]) -> " + activitySelection(new int[0][]));
        try {
            activitySelection(new int[][] {{5, 2}});
        } catch (IllegalArgumentException e) {
            System.out.println("activitySelection([[5, 2]]) -> error: " + e.getMessage());
        }
    }
}
