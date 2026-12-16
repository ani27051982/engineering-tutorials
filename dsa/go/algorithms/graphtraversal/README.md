# Graph traversal (Go)

Algorithms that walk a graph given as plain inputs (`n`, `edges`,
`directed`, `source`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Breadth-first search | [`bfs/`](bfs/README.md) | level by level on the tutorial queue | O(V + E) | O(V + E) |
| Depth-first search | [`dfs/`](dfs/README.md) | recursive pre-order, neighbours in edge order | O(V + E) | O(V + E) |
| Cycle detection | `cycledetection/` | coming | | |
| Connected components | `connectedcomponents/` | coming | | |
| Bipartite check | `bipartitecheck/` | coming | | |
