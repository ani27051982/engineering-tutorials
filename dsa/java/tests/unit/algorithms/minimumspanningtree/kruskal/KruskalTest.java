package unit.algorithms.minimumspanningtree.kruskal;

import algorithms.minimumspanningtree.kruskal.Kruskal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Kruskal}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KruskalTest {

    @Test
    void classicGraphInAcceptanceOrder() {
        int[][] edges = {{0, 1, 2}, {0, 3, 6}, {1, 2, 3}, {1, 3, 8}, {1, 4, 5}, {2, 4, 7}, {3, 4, 9}};
        assertArrayEquals(new int[][] {{0, 1, 2}, {1, 2, 3}, {1, 4, 5}, {0, 3, 6}}, Kruskal.kruskal(5, edges));
    }

    @Test
    @DisplayName("ties keep input order (stable sort), orientation is kept")
    void tiesKeepInputOrder() {
        int[][] edges = {{2, 3, 1}, {0, 1, 1}, {1, 2, 2}, {0, 2, 2}, {0, 3, 5}};
        assertArrayEquals(new int[][] {{2, 3, 1}, {0, 1, 1}, {1, 2, 2}}, Kruskal.kruskal(4, edges));
        assertArrayEquals(new int[][] {{1, 0, 7}}, Kruskal.kruskal(2, new int[][] {{1, 0, 7}}));
    }

    @Test
    void missingWeightIsFilledInAsOne() {
        assertArrayEquals(new int[][] {{0, 1, 1}, {1, 2, 4}}, Kruskal.kruskal(3, new int[][] {{1, 2, 4}, {0, 1}}));
    }

    @Test
    void selfLoopsAreNeverChosenAndNegativeWeightsWork() {
        assertArrayEquals(new int[][] {{0, 1, 2}, {1, 2, 2}}, Kruskal.kruskal(3, new int[][] {{0, 0, -5}, {0, 1, 2}, {1, 2, 2}}));
        assertArrayEquals(new int[][] {{0, 1, -3}, {1, 2, -1}}, Kruskal.kruskal(3, new int[][] {{0, 1, -3}, {1, 2, -1}, {0, 2, 0}}));
    }

    @Test
    void disconnectedGraphGivesAForest() {
        assertArrayEquals(new int[][] {{3, 4, 1}, {0, 1, 3}}, Kruskal.kruskal(5, new int[][] {{0, 1, 3}, {3, 4, 1}}));
        assertArrayEquals(new int[][] {}, Kruskal.kruskal(0, new int[][] {}));
        assertArrayEquals(new int[][] {}, Kruskal.kruskal(3, new int[][] {}));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> Kruskal.kruskal(2, new int[][] {{0, 2, 1}}));
        assertThrows(IllegalArgumentException.class, () -> Kruskal.kruskal(-1, new int[][] {}));
        assertThrows(IllegalArgumentException.class, () -> Kruskal.kruskal(2, new int[][] {{0, 1, 1, 1}}));
    }
}
