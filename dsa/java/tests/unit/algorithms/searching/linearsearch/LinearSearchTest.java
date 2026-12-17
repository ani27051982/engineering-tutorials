package unit.algorithms.searching.linearsearch;

import algorithms.searching.linearsearch.LinearSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link LinearSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LinearSearchTest {

    @Test
    void linearSearchWorksOnUnsortedData() {
        List<Integer> data = List.of(9, 2, 7, 2);
        assertEquals(1, LinearSearch.linearSearch(data, 2), "first match wins");
        assertEquals(-1, LinearSearch.linearSearch(data, 5));
        assertEquals(-1, LinearSearch.linearSearch(List.of(), 5));
    }

    @Test
    void linearSearchCanFindNull() {
        assertEquals(1, LinearSearch.linearSearch(Arrays.asList("a", null, "b"), null));
    }
}
