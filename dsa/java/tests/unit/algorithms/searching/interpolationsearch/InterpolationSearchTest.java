package unit.algorithms.searching.interpolationsearch;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.interpolationsearch.InterpolationSearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link InterpolationSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InterpolationSearchTest {

    @Test
    void edgeCases() {
        assertEquals(-1, InterpolationSearch.interpolationSearch(List.of(), 3));
        assertEquals(0, InterpolationSearch.interpolationSearch(List.of(3), 3));
        assertEquals(-1, InterpolationSearch.interpolationSearch(List.of(3), 4));
    }

    @Test
    @DisplayName("all-equal ranges do not divide by zero")
    void allEqual() {
        List<Integer> fives = Collections.nCopies(20, 5);
        assertEquals(0, InterpolationSearch.interpolationSearch(fives, 5));
        assertEquals(-1, InterpolationSearch.interpolationSearch(fives, 4));
        assertEquals(-1, InterpolationSearch.interpolationSearch(fives, 6));
    }

    @Test
    void returnsLeftmostDuplicate() {
        assertEquals(3, InterpolationSearch.interpolationSearch(List.of(1, 2, 3, 9, 9, 9, 9, 10), 9));
    }

    @Test
    @DisplayName("extreme values: the probe product needs 64 bits")
    void extremeValues() {
        List<Integer> data = List.of(Integer.MIN_VALUE, -5, 0, 7, Integer.MAX_VALUE);
        for (int i = 0; i < data.size(); i++) {
            assertEquals(i, InterpolationSearch.interpolationSearch(data, data.get(i)));
        }
        assertEquals(-1, InterpolationSearch.interpolationSearch(data, 1));
    }

    @Test
    void agreesWithBinarySearchOnRandomSortedLists() {
        Random random = new Random(17);
        for (int trial = 0; trial < 200; trial++) {
            List<Integer> data = new ArrayList<>(random.ints(random.nextInt(30), -20, 20).boxed().toList());
            Collections.sort(data);
            int target = random.nextInt(44) - 22;
            assertEquals(BinarySearch.binarySearch(data, target), InterpolationSearch.interpolationSearch(data, target),
                    data + " target " + target);
        }
    }
}
