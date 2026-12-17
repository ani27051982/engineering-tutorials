package unit.algorithms.shortestpath.floydwarshall;

import algorithms.shortestpath.floydwarshall.FloydWarshall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link FloydWarshall}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FloydWarshallTest {

    @Test
    void classicDirected() {
        Long[][] expected = {{0L, 5L, 8L, 9L}, {null, 0L, 3L, 4L}, {null, null, 0L, 1L}, {null, null, null, 0L}};
        assertArrayEquals(expected, FloydWarshall.floydWarshall(4, new int[][] {{0, 1, 5}, {0, 3, 10}, {1, 2, 3}, {2, 3, 1}}, true));
    }

    @Test
    void undirectedIsSymmetric() {
        Long[][] d = FloydWarshall.floydWarshall(4, new int[][] {{0, 1, 1}, {1, 2, 2}, {2, 3, 3}, {0, 3, 10}}, false);
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                assertEquals(d[i][j], d[j][i]);
            }
        }
        assertEquals(6L, d[0][3]);
    }

    @Test
    @DisplayName("parallel edges keep the cheapest; a positive self-loop never beats 0")
    void parallelEdgesAndSelfLoops() {
        assertArrayEquals(new Long[][] {{0L, 4L}, {null, 0L}},
                FloydWarshall.floydWarshall(2, new int[][] {{0, 1, 9}, {0, 1, 4}, {0, 1, 6}, {0, 0, 7}}, true));
    }

    @Test
    void emptyAndSingleVertex() {
        assertEquals(0, FloydWarshall.floydWarshall(0, new int[][] {}, true).length);
        assertArrayEquals(new Long[][] {{0L}}, FloydWarshall.floydWarshall(1, new int[][] {}, false));
    }

    @Test
    void negativeEdgesWithoutCycle() {
        assertArrayEquals(new Long[][] {{0L, 4L, 2L}, {null, 0L, -2L}, {null, null, 0L}},
                FloydWarshall.floydWarshall(3, new int[][] {{0, 1, 4}, {1, 2, -2}, {0, 2, 3}}, true));
    }

    @Test
    @DisplayName("any negative cycle fails the whole call, reachable from 0 or not")
    void negativeCyclesAreErrors() {
        assertThrows(IllegalArgumentException.class, () -> FloydWarshall.floydWarshall(3, new int[][] {{1, 2, -2}, {2, 1, 1}}, true));
        assertThrows(IllegalArgumentException.class, () -> FloydWarshall.floydWarshall(2, new int[][] {{1, 1, -1}}, true));
        assertThrows(IllegalArgumentException.class, () -> FloydWarshall.floydWarshall(2, new int[][] {{0, 1, -1}}, false));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> FloydWarshall.floydWarshall(2, new int[][] {{0, 2, 1}}, true));
        assertThrows(IllegalArgumentException.class, () -> FloydWarshall.floydWarshall(-1, new int[][] {}, true));
    }
}
