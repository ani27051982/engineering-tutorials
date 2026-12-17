package integration;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.exponentialsearch.ExponentialSearch;
import algorithms.searching.interpolationsearch.InterpolationSearch;
import algorithms.searching.jumpsearch.JumpSearch;
import algorithms.searching.linearsearch.LinearSearch;
import algorithms.sorting.timsort.TimSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Sorting + searching: random data is sorted with Timsort, then every sorted-search lesson (jump,
 * interpolation, exponential) must return exactly what binary search returns, which on sorted
 * data is also what linear search returns (the leftmost index).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsCoreSortedSearchesAgreeTest {

    @Test
    @DisplayName("jump, interpolation and exponential search agree with binary search")
    void everySortedSearchAgreesWithBinarySearch() {
        Random random = new Random(314);
        for (int trial = 0; trial < 300; trial++) {
            int n = random.nextInt(trial % 5 == 0 ? 500 : 40);
            int spread = 1 + random.nextInt(trial % 2 == 0 ? 10 : 1_000_000);
            List<Integer> sorted = TimSort.timSort(random.ints(n, -spread, spread + 1).boxed().toList());
            for (int probe = 0; probe < 20; probe++) {
                int target = n > 0 && random.nextBoolean()
                        ? sorted.get(random.nextInt(n))
                        : random.nextInt(2 * spread + 3) - spread - 1;
                int expected = BinarySearch.binarySearch(sorted, target);
                String context = "trial " + trial + " target " + target;
                assertEquals(LinearSearch.linearSearch(sorted, target), expected, context);
                assertEquals(expected, JumpSearch.jumpSearch(sorted, target), "jump " + context);
                assertEquals(expected, InterpolationSearch.interpolationSearch(sorted, target), "interpolation " + context);
                assertEquals(expected, ExponentialSearch.exponentialSearch(sorted, target), "exponential " + context);
            }
        }
    }
}
