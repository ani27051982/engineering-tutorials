package integration;

import algorithms.divideandconquer.mergesort.MergeSortInversions;
import algorithms.divideandconquer.quickselect.QuickSelect;
import algorithms.sorting.mergesort.MergeSort;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Quickselect agrees with sorting: for every k, {@code quickselect(a, k) == sorted(a)[k - 1]},
 * using the sorting lesson's merge sort as the oracle. The divide-and-conquer merge sort
 * (inversion counting) must also produce the same sorted list.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsMoreQuickSelectSortingTest {

    @Test
    void quickselectAgreesWithMergeSortForEveryRank() {
        Random random = new Random(31);
        for (int round = 0; round < 150; round++) {
            int[] a = random.ints(1 + random.nextInt(40), -20, 21).toArray();
            List<Integer> sorted = MergeSort.mergeSort(Arrays.stream(a).boxed().toList());
            assertEquals(sorted, MergeSortInversions.mergeSortCountInversions(a).sorted());
            for (int k = 1; k <= a.length; k++) {
                assertEquals(sorted.get(k - 1), QuickSelect.quickselect(a, k), "k=" + k + " in " + Arrays.toString(a));
            }
        }
    }

    @Test
    void medianOfALargeShuffledRange() {
        int n = 50_001;
        int[] a = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = i;
        }
        Random random = new Random(1);
        for (int i = n - 1; i > 0; i--) { // Fisher-Yates
            int j = random.nextInt(i + 1);
            int t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
        assertEquals(25_000, QuickSelect.quickselect(a, 25_001));
    }
}
