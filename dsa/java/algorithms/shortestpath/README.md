# Shortest paths

Finding the cheapest route between vertices of a weighted graph. Each algorithm lives in its own
folder (`algorithms.shortestpath.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read). A missing weight means 1; distances are `long`.

| Folder | Summary | Unreachable | Time | Space | Status |
|---|---|---|---|---|---|
| [dijkstra](dijkstra/README.md) | single source, non-negative weights, binary heap; a negative weight is an error | `-1` | O((V + E) log V) | O(V + E) | done |
| [bellmanford](bellmanford/README.md) | single source, negative weights allowed; a reachable negative cycle is an error | `null` | O(V · E) | O(V) | done |
| [floydwarshall](floydwarshall/README.md) | all pairs, negative weights allowed; any negative cycle is an error | `null` | O(V³) | O(V²) | done |
| [astar](astar/README.md) | single pair on a grid, guided by the Manhattan heuristic | `-1` | O(RC log RC) | O(RC) | done |

**Which one?** Non-negative weights, one source: Dijkstra. Negative weights: Bellman-Ford. All
pairs on a small graph: Floyd-Warshall. One target with a good heuristic: A*. Unweighted: plain
[BFS](../graphtraversal/bfs/README.md).

Tests: `tests/unit/algorithms/shortestpath/<folder>/`; the `shortestpath.json` fixture in
`tests/regression/algorithms/CoreShortestPathFixturesTest.java`; named bugs in
`CoreShortestPathNamedBugsTest.java`; `tests/integration/AlgorithmsCoreShortestPathsAgreeTest.java`
(Bellman-Ford = Dijkstra = Floyd-Warshall row s; A* = Dijkstra on grids) and
`AlgorithmsGraphReachabilityTest.java`.
