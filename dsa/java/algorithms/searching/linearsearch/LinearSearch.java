package algorithms.searching.linearsearch;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Linear search: check every element from left to right. Works on unsorted data. O(n) time,
 * O(1) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class LinearSearch {

    private LinearSearch() {
        // static helpers only
    }

    /**
     * Scans left to right for {@code target}. O(n).
     *
     * @param items  the values to scan
     * @param target the value to find (compared with {@link Objects#equals}, so {@code null} works)
     * @param <T>    element type
     * @return index of the first match, or -1
     */
    public static <T> int linearSearch(List<? extends T> items, T target) {
        for (int i = 0; i < items.size(); i++) {
            if (Objects.equals(items.get(i), target)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Demo of linear search: finds values in unsorted data, returns the first of several
     * matches, finds {@code null}, then an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.searching.linearsearch.LinearSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Linear search ==");
        List<Integer> items = List.of(7, 3, 9, 3, 1);
        // No ordering needed: every element is checked until one matches.
        System.out.println("linearSearch(" + items + ", 9) -> " + linearSearch(items, 9));
        System.out.println("linearSearch(" + items + ", 3) -> " + linearSearch(items, 3) + " (the first of two matches)");
        System.out.println("linearSearch(" + items + ", 4) -> " + linearSearch(items, 4) + " (not found)");
        // Objects.equals is used, so null can be searched for.
        System.out.println("linearSearch([a, null, b], null) -> " + linearSearch(Arrays.asList("a", null, "b"), null));
        // Edge case: an empty list has nothing to match.
        System.out.println("linearSearch([], 1) -> " + linearSearch(List.of(), 1));
        try {
            linearSearch(null, 1);
        } catch (NullPointerException e) {
            System.out.println("linearSearch(null, 1) -> error: NullPointerException (no list to scan)");
        }
    }
}
