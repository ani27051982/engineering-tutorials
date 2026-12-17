package unit.algorithms.shortestpath.bellmanford;

import algorithms.shortestpath.bellmanford.BellmanFord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link BellmanFord}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BellmanFordTest {

    private static List<Long> distances(Long... values) {
        return Arrays.asList(values);
    }

    @Test
    void negativeEdgeWithoutCycle() {
        int[][] edges = {{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 2}};
        assertEquals(distances(0L, 4L, 1L, 3L), BellmanFord.bellmanFord(4, edges, true, 0));
    }

    @Test
    @DisplayName("-1 is a real distance; unreachable is null")
    void unreachableIsNull() {
        assertEquals(distances(0L, -1L, null), BellmanFord.bellmanFord(3, new int[][] {{0, 1, -1}}, true, 0));
    }

    @Test
    void missingWeightDefaultsToOne() {
        assertEquals(distances(2L, 1L, 0L), BellmanFord.bellmanFord(3, new int[][] {{0, 1}, {1, 2}}, false, 2));
    }

    @Test
    void edgesListedBackwardsNeedSeveralRounds() {
        int[][] edges = {{3, 4, 1}, {2, 3, 1}, {1, 2, 1}, {0, 1, 1}};
        assertEquals(distances(0L, 1L, 2L, 3L, 4L), BellmanFord.bellmanFord(5, edges, true, 0));
    }

    @Test
    void zeroWeightCycleIsFine() {
        assertEquals(distances(0L, 1L, 1L), BellmanFord.bellmanFord(3, new int[][] {{0, 1, 1}, {1, 2, 0}, {2, 1, 0}}, true, 0));
    }

    @Test
    void reachableNegativeCycleIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> BellmanFord.bellmanFord(4, new int[][] {{0, 1, 1}, {1, 2, -1}, {2, 3, -1}, {3, 1, -1}}, true, 0));
        assertThrows(IllegalArgumentException.class, () -> BellmanFord.bellmanFord(2, new int[][] {{0, 1, 3}, {1, 1, -1}}, true, 0));
        assertThrows(IllegalArgumentException.class, () -> BellmanFord.bellmanFord(2, new int[][] {{0, 1, -2}}, false, 0),
                "an undirected negative edge is a negative cycle");
    }

    @Test
    void unreachableNegativeCycleIsIgnored() {
        assertEquals(distances(0L, 1L, null, null),
                BellmanFord.bellmanFord(4, new int[][] {{0, 1, 1}, {2, 3, -1}, {3, 2, -1}}, true, 0));
    }

    @Test
    void distancesUse64Bits() {
        int[][] edges = {{0, 1, 2_000_000_000}, {1, 2, 2_000_000_000}};
        assertEquals(distances(0L, 2_000_000_000L, 4_000_000_000L), BellmanFord.bellmanFord(3, edges, true, 0));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> BellmanFord.bellmanFord(2, new int[][] {}, true, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> BellmanFord.bellmanFord(2, new int[][] {{0, 2, 1}}, true, 0));
        assertThrows(IllegalArgumentException.class, () -> BellmanFord.bellmanFord(-1, new int[][] {}, true, 0));
    }
}
