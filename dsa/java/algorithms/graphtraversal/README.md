# Graph traversal

Visiting the vertices of a graph in a systematic order, and what that order tells you
(reachability, components, cycles, two-colourability). Each algorithm lives in its own folder
(`algorithms.graphtraversal.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read). Self-loops and parallel edges are allowed everywhere. A bad `n` throws `IllegalArgumentException`, a bad endpoint or source `IndexOutOfBoundsException`. Weights are ignored by every lesson in this category.

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [bfs](bfs/README.md) | breadth-first order from a source; runs on the tutorial `CircularQueue` | O(V + E) | O(V + E) | done |
| [dfs](dfs/README.md) | depth-first pre-order from a source (recursive) | O(V + E) | O(V + E) | done |
| [cycledetection](cycledetection/README.md) | `hasCycle`: three colours (directed), skip the arrival edge (undirected) | O(V + E) | O(V + E) | done |
| [connectedcomponents](connectedcomponents/README.md) | `connectedComponents`: one traversal per component, canonical order | O(V + E) | O(V + E) | done |
| [bipartitecheck](bipartitecheck/README.md) | `isBipartite`, `bipartiteColoring`: BFS two-colouring, smallest vertex gets 0 | O(V + E) | O(V + E) | done |

Tests: `tests/unit/algorithms/graphtraversal/<folder>/`; the `graphtraversal.json` fixture in
`tests/regression/algorithms/CoreGraphTraversalFixturesTest.java`; named bugs in
`CoreGraphTraversalNamedBugsTest.java`; `tests/integration/AlgorithmsCoreGraphTraversalTest.java`
(components vs BFS, forests are bipartite, colours vs BFS distance parity) and
`AlgorithmsGraphReachabilityTest.java`.
