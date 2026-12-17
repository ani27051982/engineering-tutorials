package regression.algorithms;

import algorithms.minimumspanningtree.kruskal.Kruskal;
import algorithms.minimumspanningtree.prim.Prim;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named tests for minimum spanning tree bugs that are easy to (re)introduce. Each method name
 * says which bug it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreMinimumSpanningTreeNamedBugsTest {

    private static long total(int[][] tree) {
        return Arrays.stream(tree).mapToLong(e -> e[2]).sum();
    }

    /** An unstable sort (e.g. a hand-written quicksort) may reorder equal weights and pick other edges. */
    @Test
    void kruskalUnstableSortOnTies() {
        int[][] edges = {{2, 3, 1}, {0, 1, 1}, {1, 2, 2}, {0, 2, 2}, {0, 3, 5}};
        assertArrayEquals(new int[][] {{2, 3, 1}, {0, 1, 1}, {1, 2, 2}}, Kruskal.kruskal(4, edges));
    }

    /** Growing only from vertex 0 leaves the other components out instead of returning a forest. */
    @Test
    void primOnlySpansComponentOfVertexZero() {
        int[][] edges = {{0, 1, 3}, {3, 4, 1}};
        assertEquals(2, Prim.prim(5, edges).length);
        assertEquals(4, total(Prim.prim(5, edges)));
    }

    /** Accepting a negative self-loop "because it is cheapest" adds an edge that connects nothing. */
    @Test
    void mstAcceptsNegativeSelfLoop() {
        int[][] edges = {{0, 0, -5}, {0, 1, 2}, {1, 2, 2}};
        assertEquals(4, total(Kruskal.kruskal(3, edges)));
        assertEquals(4, total(Prim.prim(3, edges)));
    }

    /** Without skipping heap entries whose vertex is already in the tree, a vertex joins twice. */
    @Test
    void primWithoutStaleEntryCheckAddsVertexTwice() {
        assertArrayEquals(new int[][] {{0, 1, 4}}, Prim.prim(2, new int[][] {{0, 1, 9}, {1, 0, 4}, {0, 1, 6}}));
        int[][] late = {{0, 1, 10}, {1, 2, 10}, {2, 3, 1}, {3, 4, 1}, {4, 5, 1}, {0, 5, 2}, {1, 4, 3}};
        int[][] tree = Prim.prim(6, late);
        assertEquals(5, tree.length);
        assertEquals(8, total(tree));
    }
}
