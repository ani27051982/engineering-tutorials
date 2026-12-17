package integration;

import datastructures.rangequery.FenwickTree;
import datastructures.rangequery.SegmentTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The segment tree and the Fenwick tree agree with each other and with brute
 * force.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class DatastructuresRangeQueryBruteForceTest {

    @Test
    @DisplayName("seeded random updates and queries: segment tree == Fenwick == brute force")
    void agreeOnRandomUpdates() {
        Random random = new Random(555);
        for (int round = 0; round < 40; round++) {
            int n = 1 + random.nextInt(64);
            int[] model = new int[n];
            for (int i = 0; i < n; i++) {
                model[i] = random.nextInt(2001) - 1000;
            }
            SegmentTree segment = new SegmentTree(model);
            FenwickTree fenwick = new FenwickTree(model);
            for (int step = 0; step < 300; step++) {
                int i = random.nextInt(n);
                if (random.nextBoolean()) {
                    int value = random.nextInt(2001) - 1000;
                    segment.update(i, value);
                    fenwick.update(i, value);
                    model[i] = value;
                } else {
                    int delta = random.nextInt(21) - 10;
                    fenwick.add(i, delta);
                    model[i] += delta;
                    segment.update(i, model[i]); // the segment tree assigns
                }
                int l = random.nextInt(n);
                int r = l + random.nextInt(n - l);
                long sum = 0;
                int min = Integer.MAX_VALUE;
                for (int k = l; k <= r; k++) {
                    sum += model[k];
                    min = Math.min(min, model[k]);
                }
                assertEquals(sum, segment.rangeSum(l, r));
                assertEquals(sum, fenwick.rangeSum(l, r));
                assertEquals(min, segment.rangeMin(l, r));
                assertEquals(fenwick.prefixSum(r), segment.rangeSum(0, r));
            }
            assertEquals(segment.toList(), fenwick.toList());
        }
    }
}
