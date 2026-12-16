# Graph ordering

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Topological sort (Kahn) | [topologicalsortkahn](topologicalsortkahn/README.md) | remove in-degree-0 vertices, FIFO seeded by ascending id; `[]` on a cycle | O(V + E) | O(V + E) |
| Topological sort (DFS) | `topologicalsortdfs/` (coming) | reverse DFS finish order | O(V + E) | O(V) |
| Kosaraju | `kosaraju/` (coming) | strongly connected components with two DFS passes | O(V + E) | O(V + E) |
| Tarjan | `tarjan/` (coming) | strongly connected components with low-link values, one pass | O(V + E) | O(V) |
