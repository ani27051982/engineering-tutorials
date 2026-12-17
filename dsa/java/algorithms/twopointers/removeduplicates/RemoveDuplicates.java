package algorithms.twopointers.removeduplicates;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Remove duplicates from a sorted list: a slow "write" pointer trails a fast "read" pointer.
 * O(n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemoveDuplicates {

    private RemoveDuplicates() {
        // static helpers only
    }

    /**
     * Returns a new list with consecutive duplicates removed from an ascending list (so every
     * value appears once). The output list plays the role of the slow write pointer. O(n).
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
     * Demo of removing duplicates from a sorted list with a slow write pointer and a fast read
     * pointer. Shows integers and strings, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.twopointers.removeduplicates.RemoveDuplicates}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Remove duplicates (two pointers) ==");
        // Sorted input puts equal values next to each other, so one comparison with the last kept value suffices.
        System.out.println("removeDuplicates([1, 1, 2, 3, 3, 3, 4]) -> " + removeDuplicates(List.of(1, 1, 2, 3, 3, 3, 4)));
        System.out.println("removeDuplicates([a, a, b, c, c]) -> " + removeDuplicates(List.of("a", "a", "b", "c", "c")));
        System.out.println("removeDuplicates([7, 7, 7]) -> " + removeDuplicates(List.of(7, 7, 7)));
        // Edge case: nothing to remove.
        System.out.println("removeDuplicates([]) -> " + removeDuplicates(List.<Integer>of()));
        try {
            removeDuplicates(Arrays.asList(1, null, 2));
        } catch (NullPointerException e) {
            System.out.println("removeDuplicates([1, null, 2]) -> error: NullPointerException (null cannot be compared)");
        }
    }
}
