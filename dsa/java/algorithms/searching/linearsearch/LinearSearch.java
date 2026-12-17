package algorithms.searching.linearsearch;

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
}
