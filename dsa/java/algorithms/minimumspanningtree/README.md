# Minimum spanning tree

The cheapest set of edges that connects every vertex of a weighted undirected graph. Both lessons
return a minimum spanning **forest** (`n - components` edges), so a disconnected graph is not an
error; negative weights are allowed and self-loops are never chosen. Each algorithm lives in its
own folder (`algorithms.minimumspanningtree.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read). Both lessons return `int[][]` rows `{u, v, w}`.

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [kruskal](kruskal/README.md) | stable-sort edges, keep each one that joins two components (union-find) | O(E log E) | O(V + E) | done |
| [prim](prim/README.md) | lazy Prim: grow a tree from vertex 0 with a min-heap, restart per component | O(E log E) | O(V + E) | done |

Both are greedy and correct by the **cut property**: the cheapest edge crossing any cut belongs to
some minimum spanning tree. When weights tie there can be several minimum trees; Kruskal's output
is pinned by its stable sort, Prim's may differ but has the same total weight.

Tests: `tests/unit/algorithms/minimumspanningtree/<folder>/`; the `minimumspanningtree.json`
fixture in `tests/regression/algorithms/CoreMinimumSpanningTreeFixturesTest.java`; named bugs in
`CoreMinimumSpanningTreeNamedBugsTest.java`; `tests/integration/AlgorithmsCoreMinimumSpanningTreeTest.java`
(Kruskal and Prim agree, edge count = n − components, brute force on small graphs).
