# Graph ordering (Rust)

Orders and groupings of the vertices of a directed graph. Each algorithm has its own folder; all
take plain inputs (`n`, `edges`) and build adjacency lists with
[`graphutil`](../graphutil/README.md).

| Folder | Function | One-line summary | Time | Status |
|---|---|---|---|---|
| [`topologicalsortkahn/`](topologicalsortkahn/README.md) | `topological_sort_kahn` | repeatedly output a vertex with in-degree 0 (FIFO queue) | O(V + E) | built |
| [`topologicalsortdfs/`](topologicalsortdfs/README.md) | `topological_sort_dfs` | reverse DFS finishing order; three colours detect a cycle | O(V + E) | built |
| [`kosaraju/`](kosaraju/README.md) | `kosaraju` | strongly connected components with two DFS passes (graph, then transpose) | O(V + E) | built |
| [`tarjan/`](tarjan/README.md) | `tarjan` | strongly connected components with one DFS and low-links | O(V + E) | built |

Topological sorts return `[]` when the graph has a cycle. SCC functions return components
normalised (each sorted, ordered by smallest vertex), so Kosaraju and Tarjan give identical
results. All DFS-based lessons here use explicit stacks, not recursion.
