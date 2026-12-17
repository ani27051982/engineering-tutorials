package unit.algorithms.searching.exponentialsearch;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.exponentialsearch.ExponentialSearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link ExponentialSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ExponentialSearchTest {

    @Test
    void edgeCases() {
        assertEquals(-1, ExponentialSearch.exponentialSearch(List.<Integer>of(), 3));
        assertEquals(0, ExponentialSearch.exponentialSearch(List.of(3), 3));
        assertEquals(-1, ExponentialSearch.exponentialSearch(List.of(3), 4));
    }

    @Test
    @DisplayName("index 0 and the last index are both reachable")
    void findsFirstAndLast() {
        List<Integer> data = IntStream.range(0, 17).map(i -> 2 * i).boxed().toList();
        assertEquals(0, ExponentialSearch.exponentialSearch(data, 0));
        assertEquals(16, ExponentialSearch.exponentialSearch(data, 32));
        assertEquals(-1, ExponentialSearch.exponentialSearch(data, 33));
        assertEquals(-1, ExponentialSearch.exponentialSearch(data, -1));
    }

    @Test
    void agreesWithBinarySearchOnEveryTargetAndLength() {
        for (int n = 0; n <= 40; n++) {
            List<Integer> data = IntStream.range(0, n).map(i -> i / 3).boxed().toList(); // triplicates
            for (int target = -1; target <= n / 3 + 1; target++) {
                assertEquals(BinarySearch.binarySearch(data, target), ExponentialSearch.exponentialSearch(data, target),
                        "n " + n + " target " + target);
            }
        }
    }

    @Test
    void worksOnAnyComparable() {
        assertEquals(2, ExponentialSearch.exponentialSearch(List.of("a", "b", "c", "c"), "c"));
    }
}
