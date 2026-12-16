# Graph ordering (Go)

Orderings and decompositions of directed graphs given as plain inputs
(`n`, `edges`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Topological sort (Kahn) | [`topologicalsortkahn/`](topologicalsortkahn/README.md) | repeatedly take an in-degree-0 vertex (FIFO, seeded ascending); [] on a cycle | O(V + E) | O(V + E) |
| Topological sort (DFS) | [`topologicalsortdfs/`](topologicalsortdfs/README.md) | reverse post-order of a DFS from 0..n-1; grey neighbour = cycle -> [] | O(V + E) | O(V + E) |
| Kosaraju (SCC) | [`kosaraju/`](kosaraju/README.md) | DFS finish order, then DFS on the transposed graph in reverse finish order | O(V + E) | O(V + E) |
| Tarjan (SCC) | [`tarjan/`](tarjan/README.md) | one DFS with discovery index, low-link and an explicit stack | O(V + E) | O(V) extra |

Both topological sorts return `[]` when the graph has a cycle (including a
self-loop), and also for `n = 0`. They return different but equally valid
orders: Kahn's takes in-degree-0 vertices in FIFO order (`[0 1 2]` for three
isolated vertices), DFS reverses the finish order (`[2 1 0]`). The SCC
algorithms return groups normalised by
[`../graphutil/groups`](../graphutil/groups/README.md), so Kosaraju and Tarjan
give identical results.
