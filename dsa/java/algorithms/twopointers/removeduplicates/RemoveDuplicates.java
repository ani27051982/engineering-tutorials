package algorithms.twopointers.removeduplicates;

import java.util.ArrayList;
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
}
