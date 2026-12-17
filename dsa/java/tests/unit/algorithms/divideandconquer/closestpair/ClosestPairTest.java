package unit.algorithms.divideandconquer.closestpair;

import algorithms.divideandconquer.closestpair.ClosestPair;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link ClosestPair}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ClosestPairTest {

    private static long brute(int[][] p) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < p.length; i++) {
            for (int j = i + 1; j < p.length; j++) {
                long dx = p[i][0] - p[j][0];
                long dy = p[i][1] - p[j][1];
                best = Math.min(best, dx * dx + dy * dy);
            }
        }
        return best;
    }

    @Test
    void twoPointsAndClassic() {
        assertEquals(25, ClosestPair.closestPair(new int[][] {{0, 0}, {3, 4}}));
        assertEquals(2, ClosestPair.closestPair(new int[][] {{2, 3}, {12, 30}, {40, 50}, {5, 1}, {12, 10}, {3, 4}}));
    }

    @Test
    void duplicatesAndCollinear() {
        assertEquals(0, ClosestPair.closestPair(new int[][] {{1, 1}, {5, 5}, {1, 1}}));
        assertEquals(9, ClosestPair.closestPair(new int[][] {{0, 0}, {0, 3}, {0, 7}, {0, 12}}));
    }

    @Test
    void pairStraddlingTheSplit() {
        int[][] p = {{0, 0}, {10, 0}, {20, 0}, {30, 0}, {31, 0}, {50, 0}, {60, 0}};
        assertEquals(1, ClosestPair.closestPair(p));
    }

    @Test
    void agreesWithBruteForceAndKeepsInput() {
        Random random = new Random(5);
        for (int round = 0; round < 200; round++) {
            int n = 2 + random.nextInt(40);
            int[][] p = new int[n][];
            for (int i = 0; i < n; i++) {
                p[i] = new int[] {random.nextInt(61) - 30, random.nextInt(61) - 30};
            }
            int[][] before = new int[n][];
            for (int i = 0; i < n; i++) {
                before[i] = p[i].clone();
            }
            assertEquals(brute(p), ClosestPair.closestPair(p));
            assertArrayEquals(before, p);
        }
    }

    @Test
    void rejectsFewerThanTwoPoints() {
        assertThrows(IllegalArgumentException.class, () -> ClosestPair.closestPair(new int[][] {}));
        assertThrows(IllegalArgumentException.class, () -> ClosestPair.closestPair(new int[][] {{1, 2}}));
        assertThrows(IllegalArgumentException.class, () -> ClosestPair.closestPair(new int[][] {{1, 2}, {3}}));
    }
}
