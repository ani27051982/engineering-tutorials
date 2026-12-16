# Graph ordering (Go)

Orderings and decompositions of directed graphs given as plain inputs
(`n`, `edges`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Topological sort (Kahn) | [`topologicalsortkahn/`](topologicalsortkahn/README.md) | repeatedly take an in-degree-0 vertex (FIFO, seeded ascending); [] on a cycle | O(V + E) | O(V + E) |
| Topological sort (DFS) | `topologicalsortdfs/` | coming | | |
| Kosaraju (SCC) | `kosaraju/` | coming | | |
| Tarjan (SCC) | `tarjan/` | coming | | |
