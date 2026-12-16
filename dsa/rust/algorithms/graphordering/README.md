# Graph ordering (Rust)

Orders and groupings of the vertices of a directed graph. Each algorithm has its own folder; all
take plain inputs (`n`, `edges`) and build adjacency lists with
[`graphutil`](../graphutil/README.md).

| Folder | Function | One-line summary | Time | Status |
|---|---|---|---|---|
| [`topologicalsortkahn/`](topologicalsortkahn/README.md) | `topological_sort_kahn` | repeatedly output a vertex with in-degree 0 (FIFO queue) | O(V + E) | built |
| `topologicalsortdfs/` | | reverse DFS finishing order | O(V + E) | coming |
| `kosaraju/` | | strongly connected components with two DFS passes | O(V + E) | coming |
| `tarjan/` | | strongly connected components with one DFS and low-links | O(V + E) | coming |
