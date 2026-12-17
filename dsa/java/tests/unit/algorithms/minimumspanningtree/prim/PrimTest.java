package unit.algorithms.minimumspanningtree.prim;

import algorithms.minimumspanningtree.prim.Prim;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Prim}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PrimTest {

    private static long total(int[][] tree) {
        return Arrays.stream(tree).mapToLong(edge -> edge[2]).sum();
    }

    @Test
    void classicGraphGrowsFromVertexZero() {
        int[][] edges = {{0, 1, 2}, {0, 3, 6}, {1, 2, 3}, {1, 3, 8}, {1, 4, 5}, {2, 4, 7}, {3, 4, 9}};
        assertArrayEquals(new int[][] {{0, 1, 2}, {1, 2, 3}, {1, 4, 5}, {0, 3, 6}}, Prim.prim(5, edges));
    }

    @Test
    @DisplayName("each edge starts at the vertex already in the tree")
    void orientationFollowsTheTree() {
        assertArrayEquals(new int[][] {{0, 1, 7}}, Prim.prim(2, new int[][] {{1, 0, 7}}));
    }

    @Test
    @DisplayName("stale heap entries are skipped: each vertex joins once, via its cheapest edge")
    void parallelEdgesKeepTheCheapest() {
        assertArrayEquals(new int[][] {{0, 1, 4}}, Prim.prim(2, new int[][] {{0, 1, 9}, {1, 0, 4}, {0, 1, 6}}));
        int[][] late = {{0, 1, 10}, {1, 2, 10}, {2, 3, 1}, {3, 4, 1}, {4, 5, 1}, {0, 5, 2}, {1, 4, 3}};
        int[][] tree = Prim.prim(6, late);
        assertEquals(5, tree.length);
        assertEquals(8, total(tree));
    }

    @Test
    void disconnectedGraphGivesAForest() {
        assertArrayEquals(new int[][] {{0, 1, 3}, {3, 4, 1}}, Prim.prim(5, new int[][] {{0, 1, 3}, {3, 4, 1}}));
        assertArrayEquals(new int[][] {}, Prim.prim(0, new int[][] {}));
    }

    @Test
    void selfLoopsAreIgnoredAndNegativeWeightsWork() {
        assertArrayEquals(new int[][] {{0, 1, 2}, {1, 2, 2}}, Prim.prim(3, new int[][] {{0, 0, -5}, {0, 1, 2}, {1, 2, 2}}));
        assertEquals(-2, total(Prim.prim(4, new int[][] {{0, 1, -3}, {1, 2, -1}, {2, 3, 4}, {0, 3, 2}, {0, 2, 0}})));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> Prim.prim(2, new int[][] {{0, 2, 1}}));
        assertThrows(IllegalArgumentException.class, () -> Prim.prim(-1, new int[][] {}));
    }
}
