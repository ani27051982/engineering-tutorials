# Graph ordering

All lessons read the edges as **directed** (`[u, v]` means u → v; weights are
ignored), take plain inputs `(n, edges)` and validate them first (`RangeError`).
`n = 0` gives `[]` for all four.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Topological sort (Kahn) | [topologicalsortkahn](topologicalsortkahn/README.md) | remove in-degree-0 vertices, FIFO seeded by ascending id; `[]` on a cycle | O(V + E) | O(V + E) |
| Topological sort (DFS) | [topologicalsortdfs](topologicalsortdfs/README.md) | reverse DFS finish order, starts in ascending id; `[]` on a cycle (grey neighbour) | O(V + E) | O(V + E) |
| Kosaraju | [kosaraju](kosaraju/README.md) | SCCs: finish order, then DFS on the transposed graph | O(V + E) | O(V + E) |
| Tarjan | [tarjan](tarjan/README.md) | SCCs: one DFS with discovery index, low-link and a stack | O(V + E) | O(V + E) |

Both topological sorts return a valid order (every edge goes forward), but usually
different ones. Both SCC algorithms return the same normalised components (each
sorted, ordered by smallest vertex; `normaliseGroups` in graphutil).
