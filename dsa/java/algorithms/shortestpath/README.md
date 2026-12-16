# Shortest paths

Finding the cheapest route between vertices of a weighted graph. Each algorithm lives in its own
folder (`algorithms.shortestpath.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [dijkstra](dijkstra/README.md) | single source, non-negative weights, binary heap; `-1` = unreachable | O((V + E) log V) | O(V + E) | done |
| bellmanford | single source, negative weights allowed, detects negative cycles | O(V · E) | O(V) | coming |
| floydwarshall | all pairs | O(V³) | O(V²) | coming |
| astar | single pair, guided by a heuristic | O(E log V) with a good heuristic | O(V) | coming |

Tests: `tests/unit/algorithms/shortestpath/<folder>/`, the `shortest_path` cases of
`graph.json` in `tests/regression/algorithms/GraphFixturesTest.java`, and
`tests/integration/AlgorithmsGraphReachabilityTest.java`.
