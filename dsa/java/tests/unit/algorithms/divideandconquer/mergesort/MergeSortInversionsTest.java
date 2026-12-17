package unit.algorithms.divideandconquer.mergesort;

import algorithms.divideandconquer.mergesort.MergeSortInversions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link MergeSortInversions}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MergeSortInversionsTest {

    @Test
    void emptyAndSingle() {
        assertEquals(new MergeSortInversions.Result(List.of(), 0), MergeSortInversions.mergeSortCountInversions(new int[] {}));
        assertEquals(new MergeSortInversions.Result(List.of(4), 0), MergeSortInversions.mergeSortCountInversions(new int[] {4}));
    }

    @Test
    void smallExamples() {
        var r = MergeSortInversions.mergeSortCountInversions(new int[] {2, 4, 1, 3, 5});
        assertEquals(List.of(1, 2, 3, 4, 5), r.sorted());
        assertEquals(3, r.inversions());
        assertEquals(10, MergeSortInversions.mergeSortCountInversions(new int[] {5, 4, 3, 2, 1}).inversions());
        assertEquals(0, MergeSortInversions.mergeSortCountInversions(new int[] {2, 2, 2, 2}).inversions());
    }

    @Test
    void reversedLargeInputNeedsLong() {
        int n = 100_000;
        int[] reversed = IntStream.range(0, n).map(i -> n - i).toArray();
        assertEquals((long) n * (n - 1) / 2, MergeSortInversions.mergeSortCountInversions(reversed).inversions());
    }

    @Test
    void agreesWithPairCountingAndKeepsInput() {
        Random random = new Random(11);
        for (int round = 0; round < 100; round++) {
            int[] a = random.ints(random.nextInt(30), -5, 6).toArray();
            int[] before = a.clone();
            long brute = 0;
            for (int i = 0; i < a.length; i++) {
                for (int j = i + 1; j < a.length; j++) {
                    if (a[i] > a[j]) {
                        brute++;
                    }
                }
            }
            assertEquals(brute, MergeSortInversions.mergeSortCountInversions(a).inversions());
            assertArrayEquals(before, a);
        }
    }
}
