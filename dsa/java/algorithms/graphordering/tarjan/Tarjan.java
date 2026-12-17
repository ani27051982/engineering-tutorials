package algorithms.graphordering.tarjan;

import algorithms.graphutil.GraphGroups;
import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Tarjan's strongly connected components: one depth-first pass with discovery indices,
 * low-links and an explicit stack of "open" vertices. O(V + E) time, O(V) extra space besides
 * the adjacency lists.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tarjan {

    private static final int UNVISITED = -1;

    private Tarjan() {
        // static helpers only
    }

    /**
     * Strongly connected components of a directed graph. O(V + E).
     *
     * <p>Each vertex gets a discovery {@code index} and a {@code low} value: the smallest index
     * reachable from its DFS subtree using at most one edge back to a vertex that is still on
     * the component stack. Vertices are pushed on that stack when discovered.
     * <ul>
     *   <li>Tree edge {@code u -> v} (v unvisited): recurse, then
     *       {@code low[u] = min(low[u], low[v])}.</li>
     *   <li>Edge to a {@code v} still <em>on the stack</em>: {@code v} belongs to an SCC that is
     *       still open, so {@code low[u] = min(low[u], index[v])}.</li>
     *   <li>Edge to a {@code v} that is visited but off the stack: {@code v}'s SCC is already
     *       complete and cannot contain {@code u}; ignore it. Using it would glue separate
     *       components together.</li>
     * </ul>
     * When {@code low[u] == index[u]} after exploring {@code u}, nothing in its subtree reaches
     * above {@code u}: {@code u} is the root of an SCC, which is everything on the stack down to
     * {@code u}. Pop it off.
     *
     * @param n     number of vertices ({@code 0 .. n-1})
     * @param edges directed edges, each {@code {u, v}} or {@code {u, v, w}} (weights are ignored)
     * @return the SCCs, each ascending, ordered by smallest vertex; {@code []} when {@code n == 0}
     * @throws IllegalArgumentException  if {@code n} is negative or an edge is malformed
     * @throws IndexOutOfBoundsException if an edge endpoint is not a vertex
     */
    public static List<List<Integer>> tarjan(int n, int[][] edges) {
        State state = new State(GraphUtil.adjacencyLists(n, edges, true), n);
        for (int v = 0; v < n; v++) {
            if (state.index[v] == UNVISITED) {
                state.visit(v);
            }
        }
        return GraphGroups.normalise(state.components);
    }

    /** The bookkeeping of one run, so the recursive method does not need eight parameters. */
    private static final class State {
        private final List<List<Edge>> adjacency;
        private final int[] index;
        private final int[] low;
        private final boolean[] onStack;
        private final Deque<Integer> stack = new ArrayDeque<>();
        private final List<List<Integer>> components = new ArrayList<>();
        private int nextIndex;

        State(List<List<Edge>> adjacency, int n) {
            this.adjacency = adjacency;
            index = new int[n];
            low = new int[n];
            onStack = new boolean[n];
            Arrays.fill(index, UNVISITED);
        }

        void visit(int u) {
            index[u] = nextIndex;
            low[u] = nextIndex;
            nextIndex++;
            stack.push(u);
            onStack[u] = true;
            for (Edge e : adjacency.get(u)) {
                int v = e.to();
                if (index[v] == UNVISITED) {
                    visit(v);
                    low[u] = Math.min(low[u], low[v]);
                } else if (onStack[v]) {
                    low[u] = Math.min(low[u], index[v]);
                }
                // else: v's component is already finished; it cannot contain u.
            }
            if (low[u] == index[u]) { // u is the root of an SCC: pop it
                List<Integer> component = new ArrayList<>();
                int v;
                do {
                    v = stack.pop();
                    onStack[v] = false;
                    component.add(v);
                } while (v != u);
                components.add(component);
            }
        }
    }

    /**
     * Demo of Tarjan's algorithm: the same strongly connected components as the Kosaraju demo,
     * found in ONE depth-first search with discovery times, low-links and a stack. Also a
     * self-loop, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.graphordering.tarjan.Tarjan}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Tarjan (strongly connected components) ==");
        int[][] edges = {{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}};
        System.out.println("edges " + Arrays.deepToString(edges) + ", n = 6");
        // A vertex whose low-link equals its own discovery time is the root of an SCC: pop the
        // stack down to it.
        System.out.println("tarjan -> " + tarjan(6, edges));
        System.out.println("tarjan(self-loop [[0, 0], [0, 1]]) -> " + tarjan(2, new int[][] {{0, 0}, {0, 1}}) + " (a self-loop does not merge anything)");
        // Edge case: one vertex.
        System.out.println("tarjan(n = 1) -> " + tarjan(1, new int[0][]));
        try {
            tarjan(2, new int[][] {{0}});
        } catch (IllegalArgumentException e) {
            System.out.println("tarjan(edge {0}) -> error: " + e.getMessage());
        }
    }
}
