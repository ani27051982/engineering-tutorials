package unit.algorithms.sorting.bucketsort;

import algorithms.sorting.bucketsort.BucketSort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link BucketSort}. It sorts integer keys, so the generic {@code SortingContract}
 * checks (which also sort strings) are repeated here for integers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BucketSortTest {

    /** A record sorted by {@code key}; {@code tag} shows the original order. */
    private record Tagged(int key, String tag) {
    }

    @Test
    void sortsEdgeCases() {
        assertEquals(List.of(), BucketSort.bucketSort(List.of()));
        assertEquals(List.of(7), BucketSort.bucketSort(List.of(7)));
        assertEquals(List.of(1, 2, 3), BucketSort.bucketSort(List.of(1, 2, 3)));
        assertEquals(List.of(1, 2, 3), BucketSort.bucketSort(List.of(3, 2, 1)));
        assertEquals(List.of(4, 4, 4), BucketSort.bucketSort(List.of(4, 4, 4)));
        assertEquals(List.of(-5, -1, 0, 3, 3), BucketSort.bucketSort(List.of(3, -1, 0, 3, -5)));
    }

    @Test
    void matchesCollectionsSortOnRandomInput() {
        Random random = new Random(42);
        for (int trial = 0; trial < 50; trial++) {
            List<Integer> input = random.ints(random.nextInt(80), -1_000, 1_000).boxed().toList();
            List<Integer> expected = new ArrayList<>(input);
            Collections.sort(expected);
            assertEquals(expected, BucketSort.bucketSort(input), "input " + input);
        }
    }

    @Test
    @DisplayName("the input list is never modified")
    void doesNotMutateInput() {
        List<Integer> input = new ArrayList<>(List.of(5, 1, 4, 2, 3));
        BucketSort.bucketSort(input);
        assertEquals(List.of(5, 1, 4, 2, 3), input);
    }

    @Test
    @DisplayName("bucketSortByKey is stable and compares keys only")
    void byKeyIsStable() {
        List<Tagged> input = List.of(new Tagged(2, "d"), new Tagged(-1, "c"), new Tagged(2, "b"), new Tagged(-1, "a"));
        assertEquals(List.of("c", "a", "d", "b"), BucketSort.bucketSortByKey(input, Tagged::key).stream().map(Tagged::tag).toList());
    }

    @Test
    @DisplayName("the maximum (even twice) lands in the last bucket, not out of range")
    void maximumLandsInLastBucket() {
        assertEquals(List.of(0, 5, 10, 10), BucketSort.bucketSort(List.of(10, 0, 10, 5)));
    }

    @Test
    @DisplayName("full int range: the bucket index product needs 64 bits")
    void handlesFullIntRange() {
        List<Integer> input = List.of(Integer.MAX_VALUE, 0, Integer.MIN_VALUE, 7, -7);
        assertEquals(List.of(Integer.MIN_VALUE, -7, 0, 7, Integer.MAX_VALUE), BucketSort.bucketSort(input));
    }
}
