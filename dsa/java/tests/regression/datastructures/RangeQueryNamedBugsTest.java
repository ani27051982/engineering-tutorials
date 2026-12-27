package regression.datastructures;

import datastructures.rangequery.FenwickTree;
import datastructures.rangequery.SegmentTree;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regression tests for the segment tree and the Fenwick tree.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class RangeQueryNamedBugsTest {

    /** update() that ADDED the value instead of assigning it doubled the effect of a repeat. */
    @Test
    void segmentTreeUpdateIsAssignmentNotIncrement() {
        SegmentTree t = new SegmentTree(new int[] {1, 2, 3});
        t.update(1, 10);
        t.update(1, 10);
        assertEquals(14, t.rangeSum(0, 2));
        assertEquals(10, t.get(1));
        FenwickTree f = new FenwickTree(new int[] {1, 2, 3});
        f.update(1, 10);
        f.update(1, 10);
        assertEquals(14, f.rangeSum(0, 2));
    }

    /** prefixSum(i) includes a[i]; an off-by-one version returned a[0..i-1]. */
    @Test
    void fenwickPrefixSumIsInclusive() {
        FenwickTree f = new FenwickTree(new int[] {5, 1, 4});
        assertEquals(5, f.prefixSum(0));
        assertEquals(6, f.prefixSum(1));
        assertEquals(10, f.prefixSum(2));
        assertEquals(1, f.rangeSum(1, 1));
    }

    /** update() computed its delta in an int: -2 * 10^9 to 2 * 10^9 wrapped and broke every later sum. */
    @Test
    void fenwickUpdateDeltaNeeds64Bits() {
        FenwickTree f = new FenwickTree(new int[] {-2_000_000_000, 1});
        f.update(0, 2_000_000_000);
        assertEquals(2_000_000_000L, f.prefixSum(0));
        assertEquals(2_000_000_001L, f.rangeSum(0, 1));
    }

    /** Trees that assumed a power-of-two length lost or double-counted the tail (n = 7, n = 11). */
    @Test
    void rangeQueryNonPowerOfTwoLength() {
        for (int n : new int[] {7, 11}) {
            int[] values = new int[n];
            for (int i = 0; i < n; i++) {
                values[i] = (i * 7) % 5 - 2;
            }
            SegmentTree s = new SegmentTree(values);
            FenwickTree f = new FenwickTree(values);
            for (int l = 0; l < n; l++) {
                long sum = 0;
                int min = Integer.MAX_VALUE;
                for (int r = l; r < n; r++) {
                    sum += values[r];
                    min = Math.min(min, values[r]);
                    assertEquals(sum, s.rangeSum(l, r), "segment sum " + l + ".." + r);
                    assertEquals(min, s.rangeMin(l, r), "segment min " + l + ".." + r);
                    assertEquals(sum, f.rangeSum(l, r), "fenwick sum " + l + ".." + r);
                }
            }
        }
    }
}
