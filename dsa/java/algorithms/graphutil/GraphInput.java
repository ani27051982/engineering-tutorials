package algorithms.graphutil;

/**
 * Validation and weight lookup for lessons that work on the raw edge list instead of adjacency
 * lists (Bellman-Ford relaxes edges in input order, Kruskal sorts them, Floyd-Warshall fills a
 * matrix). Support code, not a lesson.
 *
 * <p>The rules are the same as {@link GraphUtil#adjacencyLists}: {@code n >= 0}, every edge is
 * {@code {u, v}} or {@code {u, v, w}}, and every endpoint is in {@code [0, n)}. Validating the
 * whole input <em>before</em> doing any work means a bad edge at the end of the list cannot leave
 * a half-computed answer behind.
 *
 * @author Animesh Kumar Dubey
 */
public final class GraphInput {

    private GraphInput() {
        // static helpers only
    }

    /**
     * Checks a plain graph input. O(E).
     *
     * @param n     number of vertices
     * @param edges each row is {@code {u, v}} or {@code {u, v, w}}
     * @throws IllegalArgumentException  if {@code n} is negative or an edge has neither 2 nor 3 entries
     * @throws IndexOutOfBoundsException if an edge names a vertex outside {@code [0, n)}
     */
    public static void validate(int n, int[][] edges) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0, got " + n);
        }
        for (int[] edge : edges) {
            if (edge.length != 2 && edge.length != 3) {
                throw new IllegalArgumentException("an edge is {u, v} or {u, v, w}, got " + edge.length + " values");
            }
            GraphUtil.checkVertex(n, edge[0]);
            GraphUtil.checkVertex(n, edge[1]);
        }
    }

    /**
     * The weight of an edge row: its third entry, or 1 when the row is {@code {u, v}}.
     *
     * @param edge an edge row
     * @return the weight
     */
    public static int weight(int[] edge) {
        return edge.length == 3 ? edge[2] : 1;
    }
}
