package unit.datastructures.rangequery;

import datastructures.rangequery.FenwickTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link FenwickTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FenwickTreeTest {

    @Test
    void emptyTree() {
        FenwickTree t = new FenwickTree(new int[0]);
        assertEquals(0, t.size());
        assertEquals(List.of(), t.toList());
        assertThrows(IndexOutOfBoundsException.class, () -> t.rangeSum(0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> t.get(0));
        assertThrows(IndexOutOfBoundsException.class, () -> t.update(0, 1));
    }

    @Test
    void singleElement() {
        FenwickTree t = new FenwickTree(new int[] {42});
        assertEquals(42, t.rangeSum(0, 0));
        t.update(0, -1);
        assertEquals(-1, t.rangeSum(0, 0));
        assertEquals(List.of(-1), t.toList());
    }

    @Test
    void sumsAndAssignment() {
        int[] input = {5, -2, 7, 0, 3};
        FenwickTree t = new FenwickTree(input);
        input[0] = 1000; // the tree copied its input
        assertEquals(13L, t.rangeSum(0, 4));
        assertEquals(5L, t.rangeSum(1, 2));
        t.update(2, 1);
        t.update(2, 1); // assignment: repeating changes nothing
        assertEquals(7L, t.rangeSum(0, 4));
        assertEquals(1, t.get(2));
        assertEquals(List.of(5, -2, 1, 0, 3), t.toList());
    }

    @Test
    @DisplayName("bad ranges and indices throw and change nothing")
    void errors() {
        FenwickTree t = new FenwickTree(new int[] {1, 2, 3});
        assertThrows(IndexOutOfBoundsException.class, () -> t.rangeSum(2, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> t.rangeSum(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> t.rangeSum(0, 3));
        assertThrows(IndexOutOfBoundsException.class, () -> t.update(3, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> t.get(-1));
        assertEquals(List.of(1, 2, 3), t.toList());
    }

    @Test
    @DisplayName("sums do not overflow int")
    void longSums() {
        FenwickTree t = new FenwickTree(new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE});
        assertEquals(2L * Integer.MAX_VALUE, t.rangeSum(0, 1));
    }

    @Test
    void prefixSumAndAdd() {
        FenwickTree t = new FenwickTree(new int[] {5, -2, 7, 0, 3});
        assertEquals(5, t.prefixSum(0));
        assertEquals(10, t.prefixSum(2));
        assertEquals(13, t.prefixSum(4));
        t.add(1, 4);
        assertEquals(2, t.get(1));
        assertEquals(14, t.prefixSum(2));
        assertThrows(IndexOutOfBoundsException.class, () -> t.prefixSum(5));
        assertThrows(IndexOutOfBoundsException.class, () -> t.prefixSum(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> t.add(5, 1));
    }

    @Test
    @DisplayName("random updates agree with a brute-force array")
    void matchesBruteForce() {
        Random random = new Random(13);
        for (int n = 1; n <= 33; n++) {
            int[] model = new int[n];
            for (int i = 0; i < n; i++) {
                model[i] = random.nextInt(21) - 10;
            }
            FenwickTree t = new FenwickTree(model);
            for (int step = 0; step < 100; step++) {
                int i = random.nextInt(n);
                int value = random.nextInt(21) - 10;
                t.update(i, value);
                model[i] = value;
                int l = random.nextInt(n);
                int r = l + random.nextInt(n - l);
                long sum = 0;
                for (int k = l; k <= r; k++) {
                    sum += model[k];
                }
                assertEquals(sum, t.rangeSum(l, r));
            }
        }
    }

    @Test
    @DisplayName("update between far apart ints keeps the sums right (the delta needs a long)")
    void updateDeltaDoesNotOverflow() {
        FenwickTree t = new FenwickTree(new int[] {-2_000_000_000, 1});
        t.update(0, 2_000_000_000); // delta = 4 * 10^9
        assertEquals(2_000_000_000, t.get(0));
        assertEquals(2_000_000_000L, t.prefixSum(0));
        assertEquals(2_000_000_001L, t.rangeSum(0, 1));
    }

    @Test
    @DisplayName("add past the int range of an element throws and changes nothing")
    void addOutOfIntRange() {
        FenwickTree t = new FenwickTree(new int[] {2_000_000_000, 1});
        assertThrows(ArithmeticException.class, () -> t.add(0, 2_000_000_000));
        assertEquals(List.of(2_000_000_000, 1), t.toList());
        assertEquals(2_000_000_001L, t.rangeSum(0, 1));
    }
}
