# Graph ordering

Orders and groupings that come from the structure of a directed graph: topological orders of
DAGs and strongly connected components. Each algorithm lives in its own folder
(`algorithms.graphordering.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | Kahn's algorithm, FIFO seeded in ascending id; `[]` on a cycle | O(V + E) | O(V + E) | done |
| topologicalsortdfs | reverse DFS post-order | O(V + E) | O(V + E) | coming |
| kosaraju | strongly connected components with two DFS passes | O(V + E) | O(V + E) | coming |
| tarjan | strongly connected components with one DFS and low-links | O(V + E) | O(V) | coming |

Tests: `tests/unit/algorithms/graphordering/<folder>/` and the `topological` cases of
`graph.json` in `tests/regression/algorithms/GraphFixturesTest.java`.
