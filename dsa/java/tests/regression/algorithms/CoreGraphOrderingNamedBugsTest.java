package regression.algorithms;

import algorithms.graphordering.kosaraju.Kosaraju;
import algorithms.graphordering.tarjan.Tarjan;
import algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs;
import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named tests for graph ordering bugs that are easy to (re)introduce. Each method name says which
 * bug it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreGraphOrderingNamedBugsTest {

    /** A LIFO stack instead of the FIFO queue still gives a valid order, but not the specified one. */
    @Test
    void kahnUsesStackInsteadOfFifoQueue() {
        assertEquals(List.of(4, 5, 2, 0, 3, 1),
                TopologicalSortKahn.topologicalSort(6, new int[][] {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}}));
        assertEquals(List.of(1, 3, 4, 0, 2),
                TopologicalSortKahn.topologicalSort(5, new int[][] {{3, 4}, {1, 4}, {3, 0}, {1, 2}, {0, 2}}));
    }

    /** Returning the post-order itself (not reversed) puts every edge backwards. */
    @Test
    void topologicalDfsForgetsToReversePostOrder() {
        assertEquals(List.of(0, 1, 2, 3), TopologicalSortDfs.topologicalSortDfs(4, new int[][] {{0, 1}, {1, 2}, {2, 3}}));
        assertEquals(List.of(2, 1, 0), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {}));
    }

    /** A visited flag alone cannot see back edges, so cycles (and self-loops) produce an "order". */
    @Test
    void topologicalDfsMissesCycleViaVisitedFlagOnly() {
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(4, new int[][] {{0, 1}, {2, 3}, {3, 2}}));
        assertEquals(List.of(), TopologicalSortDfs.topologicalSortDfs(3, new int[][] {{0, 1}, {1, 1}, {1, 2}}));
    }

    /** Lowering low-links through vertices already popped into a finished SCC merges separate SCCs. */
    @Test
    void tarjanLowLinkUsesVerticesNotOnStack() {
        assertEquals(List.of(List.of(0, 1, 2), List.of(3, 4), List.of(5)),
                Tarjan.tarjan(6, new int[][] {{3, 4}, {4, 3}, {0, 1}, {1, 2}, {2, 0}, {2, 3}, {5, 5}}));
        assertEquals(List.of(List.of(0), List.of(1, 3), List.of(2, 4)),
                Tarjan.tarjan(5, new int[][] {{4, 2}, {2, 4}, {1, 3}, {3, 1}, {0, 4}}));
    }

    /** Running Kosaraju's second pass on the original graph leaks across components and merges them. */
    @Test
    void kosarajuSecondPassOnOriginalGraph() {
        int[][] edges = {{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 5}, {5, 3}, {6, 5}, {6, 7}, {7, 6}};
        assertEquals(List.of(List.of(0, 1, 2), List.of(3, 4, 5), List.of(6, 7)), Kosaraju.kosaraju(8, edges));
    }
}
