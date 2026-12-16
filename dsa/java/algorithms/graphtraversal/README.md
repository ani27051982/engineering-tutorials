# Graph traversal

Visiting the vertices of a graph in a systematic order, and what that order tells you
(reachability, components, cycles, two-colourability). Each algorithm lives in its own folder
(`algorithms.graphtraversal.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [bfs](bfs/README.md) | breadth-first order from a source; runs on the tutorial `CircularQueue` | O(V + E) | O(V + E) | done |
| [dfs](dfs/README.md) | depth-first pre-order from a source (recursive) | O(V + E) | O(V + E) | done |
| cycledetection | does the (directed or undirected) graph contain a cycle? | O(V + E) | O(V) | coming |
| connectedcomponents | label every vertex with its component | O(V + E) | O(V) | coming |
| bipartitecheck | can the vertices be two-coloured? | O(V + E) | O(V) | coming |

Tests: `tests/unit/algorithms/graphtraversal/<folder>/`, the `traversal` cases of `graph.json`
in `tests/regression/algorithms/GraphFixturesTest.java`, and
`tests/integration/AlgorithmsGraphReachabilityTest.java`.
