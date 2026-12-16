package unit.algorithms.searching;

import algorithms.searching.Searching;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Unit tests for {@link Searching}. */
@Tag("unit")
class SearchingTest {

    private static final List<Integer> SORTED = List.of(1, 3, 5, 7, 9);

    @Test
    void linearSearchWorksOnUnsortedData() {
        List<Integer> data = List.of(9, 2, 7, 2);
        assertEquals(1, Searching.linearSearch(data, 2));
        assertEquals(-1, Searching.linearSearch(data, 5));
        assertEquals(-1, Searching.linearSearch(List.of(), 5));
    }

    @Test
    void binarySearchHitsAndMisses() {
        assertEquals(0, Searching.binarySearch(SORTED, 1));
        assertEquals(4, Searching.binarySearch(SORTED, 9));
        assertEquals(2, Searching.binarySearch(SORTED, 5));
        assertEquals(-1, Searching.binarySearch(SORTED, 6));
        assertEquals(-1, Searching.binarySearch(SORTED, 0));
        assertEquals(-1, Searching.binarySearch(SORTED, 10));
        assertEquals(-1, Searching.binarySearch(List.<Integer>of(), 1));
    }

    @Test
    @DisplayName("binary search returns the leftmost duplicate")
    void binarySearchLeftmost() {
        assertEquals(1, Searching.binarySearch(List.of(1, 2, 2, 2, 3), 2));
        assertEquals(0, Searching.binarySearch(List.of(4, 4, 4, 4), 4));
    }

    @Test
    void lowerBoundIsTheInsertionPoint() {
        assertEquals(0, Searching.lowerBound(SORTED, -10));
        assertEquals(0, Searching.lowerBound(SORTED, 1));
        assertEquals(3, Searching.lowerBound(SORTED, 6));
        assertEquals(5, Searching.lowerBound(SORTED, 10));
        assertEquals(0, Searching.lowerBound(List.<Integer>of(), 3));
    }

    @Test
    void searchRotatedFindsEveryElement() {
        List<Integer> rotated = List.of(4, 5, 6, 7, 0, 1, 2);
        for (int i = 0; i < rotated.size(); i++) {
            assertEquals(i, Searching.searchRotated(rotated, rotated.get(i)));
        }
        assertEquals(-1, Searching.searchRotated(rotated, 3));
        assertEquals(-1, Searching.searchRotated(List.of(), 3));
        assertEquals(2, Searching.searchRotated(List.of(1, 2, 3), 3), "rotation by 0 is plain sorted");
    }

    @Test
    void integerSquareRoot() {
        assertEquals(0, Searching.integerSquareRoot(0));
        assertEquals(1, Searching.integerSquareRoot(3));
        assertEquals(2, Searching.integerSquareRoot(4));
        assertEquals(31, Searching.integerSquareRoot(1023));
        assertEquals(3_037_000_499L, Searching.integerSquareRoot(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> Searching.integerSquareRoot(-1));
    }
}
