package unit.algorithms.searching.binarysearch;

import algorithms.searching.binarysearch.BinarySearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link BinarySearch}: leftmost search, lower bound and rotated
 * search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BinarySearchTest {

    private static final List<Integer> SORTED = List.of(1, 3, 5, 7, 9);

    @Test
    void binarySearchHitsAndMisses() {
        assertEquals(0, BinarySearch.binarySearch(SORTED, 1));
        assertEquals(4, BinarySearch.binarySearch(SORTED, 9));
        assertEquals(2, BinarySearch.binarySearch(SORTED, 5));
        assertEquals(-1, BinarySearch.binarySearch(SORTED, 6));
        assertEquals(-1, BinarySearch.binarySearch(SORTED, 0));
        assertEquals(-1, BinarySearch.binarySearch(SORTED, 10));
        assertEquals(-1, BinarySearch.binarySearch(List.<Integer>of(), 1));
    }

    @Test
    @DisplayName("binary search returns the leftmost duplicate")
    void binarySearchLeftmost() {
        assertEquals(1, BinarySearch.binarySearch(List.of(1, 2, 2, 2, 3), 2));
        assertEquals(0, BinarySearch.binarySearch(List.of(4, 4, 4, 4), 4));
    }

    @Test
    void lowerBoundIsTheInsertionPoint() {
        assertEquals(0, BinarySearch.lowerBound(SORTED, -10));
        assertEquals(0, BinarySearch.lowerBound(SORTED, 1));
        assertEquals(3, BinarySearch.lowerBound(SORTED, 6));
        assertEquals(5, BinarySearch.lowerBound(SORTED, 10));
        assertEquals(0, BinarySearch.lowerBound(List.<Integer>of(), 3));
    }

    @Test
    void searchRotatedFindsEveryElement() {
        List<Integer> rotated = List.of(4, 5, 6, 7, 0, 1, 2);
        for (int i = 0; i < rotated.size(); i++) {
            assertEquals(i, BinarySearch.searchRotated(rotated, rotated.get(i)));
        }
        assertEquals(-1, BinarySearch.searchRotated(rotated, 3));
        assertEquals(-1, BinarySearch.searchRotated(List.of(), 3));
        assertEquals(2, BinarySearch.searchRotated(List.of(1, 2, 3), 3), "rotation by 0 is plain sorted");
    }
}
