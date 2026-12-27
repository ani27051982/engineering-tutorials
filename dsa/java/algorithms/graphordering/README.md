# Graph ordering

Orders and groupings that come from the structure of a directed graph: topological orders of
DAGs and strongly connected components. Each algorithm lives in its own folder
(`algorithms.graphordering.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read). Every lesson here treats edges as directed and ignores weights.

| Folder | Summary | Result | Time | Space | Status |
|---|---|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | Kahn's algorithm, FIFO seeded in ascending id | order, `[]` on a cycle | O(V + E) | O(V + E) | done |
| [topologicalsortdfs](topologicalsortdfs/README.md) | reverse DFS post-order, starts in ascending id | order, `[]` on a cycle | O(V + E) | O(V + E) | done |
| [kosaraju](kosaraju/README.md) | SCCs with two DFS passes (second on the transposed graph) | normalised SCCs | O(V + E) | O(V + E) | done |
| [tarjan](tarjan/README.md) | SCCs with one DFS, low-links and a stack | normalised SCCs | O(V + E) | O(V) besides the adjacency lists | done |

"Normalised" means each component ascending and components ordered by their smallest vertex
(see `GraphGroups` in [`../graphutil`](../graphutil/README.md)). `n = 0` gives `[]` everywhere.

Tests: `tests/unit/algorithms/graphordering/<folder>/`; the `graphordering.json` fixture in
`tests/regression/algorithms/CoreGraphOrderingFixturesTest.java`; named bugs in
`CoreGraphOrderingNamedBugsTest.java`; `tests/integration/AlgorithmsCoreGraphOrderingTest.java`
(Kosaraju = Tarjan; both topological sorts valid exactly on acyclic graphs).
