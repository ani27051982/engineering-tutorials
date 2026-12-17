package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.arrays.ParallelArraysExample;
import com.tutorials.java8.comparators.ComparatorExample;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ParallelArraysExample} and {@link ComparatorExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ArraysAndComparatorsTest {

    @Test
    void parallelSortAgreesWithSortAboveThreshold() {
        assertTrue(ParallelArraysExample.parallelSortMatchesSort(50_000, 1));
        assertTrue(ParallelArraysExample.parallelSortMatchesSort(0, 1)); // empty array edge case
    }

    @Test
    void parallelSortRangeLeavesOutsideUntouched() {
        assertArrayEquals(new int[] {9, 1, 4, 7, 8, 2}, ParallelArraysExample.parallelSortRange(new int[] {9, 4, 7, 1, 8, 2}, 1, 5));
        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> ParallelArraysExample.parallelSortRange(new int[] {1}, 0, 5));
    }

    @Test
    void parallelPrefixSetAllAndStreamRange() {
        assertArrayEquals(new int[] {1, 3, 6, 10}, ParallelArraysExample.runningTotals(new int[] {1, 2, 3, 4}));
        assertArrayEquals(new int[] {3, 3, 4, 4, 5}, ParallelArraysExample.runningMax(new int[] {3, 1, 4, 1, 5}));
        assertArrayEquals(new long[] {0, 1, 4}, ParallelArraysExample.squares(3));
        assertEquals(5, ParallelArraysExample.sumRange(new int[] {1, 2, 3}, 1, 3));
    }

    @Test
    void multiKeyComparatorWithNullsLastAndPerKeyReverse() {
        assertEquals("[Ann, Ben, Mia, Ola, Zed]", ComparatorExample.byDeptThenSalaryDescThenName(ComparatorExample.staff()).toString());
        // reversed() on the whole comparator; the stable sort keeps Mia before Ben (input order).
        assertEquals("[Ann, Mia, Ben, Ola, Zed]", ComparatorExample.bySalaryDescending(ComparatorExample.staff()).toString());
    }

    @Test
    void subtractionComparatorOverflows() {
        assertEquals("MIN_VALUE vs 1: subtraction says 1 (wrong), naturalOrder says -1", ComparatorExample.subtractionOverflow());
    }

    @Test
    void entryComparators() {
        Map<String, Integer> scores = new LinkedHashMap<>();
        scores.put("b", 1);
        scores.put("a", 1);
        scores.put("c", 5);
        assertEquals("{c=5, a=1, b=1}", ComparatorExample.leaderboard(scores).toString());
    }
}
