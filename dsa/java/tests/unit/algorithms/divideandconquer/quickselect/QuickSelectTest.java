package unit.algorithms.divideandconquer.quickselect;

import algorithms.divideandconquer.quickselect.QuickSelect;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Arrays;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link QuickSelect}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class QuickSelectTest {

    @Test
    void classic() {
        assertEquals(2, QuickSelect.quickselect(new int[] {3, 2, 1, 5, 6, 4}, 2));
        assertEquals(5, QuickSelect.quickselect(new int[] {3, 2, 1, 5, 6, 4}, 5));
    }

    @Test
    void minimumMaximumAndSingle() {
        int[] a = {9, -3, 7, 0};
        assertEquals(-3, QuickSelect.quickselect(a, 1));
        assertEquals(9, QuickSelect.quickselect(a, 4));
        assertEquals(42, QuickSelect.quickselect(new int[] {42}, 1));
    }

    @Test
    void duplicatesCountSeparately() {
        int[] a = {3, 1, 3, 2, 3};
        int[] sorted = a.clone();
        Arrays.sort(sorted);
        for (int k = 1; k <= a.length; k++) {
            assertEquals(sorted[k - 1], QuickSelect.quickselect(a, k));
        }
        assertArrayEquals(new int[] {3, 1, 3, 2, 3}, a);
    }

    @Test
    @Timeout(5)
    void allEqualInputTerminates() {
        int[] a = new int[2_000];
        Arrays.fill(a, 7);
        assertEquals(7, QuickSelect.quickselect(a, 1_000));
    }

    @Test
    void sortedInput() {
        int[] a = IntStream.range(0, 1_000).toArray();
        assertEquals(499, QuickSelect.quickselect(a, 500));
    }

    @Test
    void rejectsKOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> QuickSelect.quickselect(new int[] {1, 2, 3}, 0));
        assertThrows(IllegalArgumentException.class, () -> QuickSelect.quickselect(new int[] {1, 2, 3}, 4));
        assertThrows(IllegalArgumentException.class, () -> QuickSelect.quickselect(new int[] {}, 1));
    }
}
