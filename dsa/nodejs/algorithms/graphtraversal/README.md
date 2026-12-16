# Graph traversal

All lessons take plain inputs (`n`, `edges`, `directed`, `source`) and build
adjacency lists with [`../graphutil`](../graphutil/README.md).

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Breadth-first search | [bfs](bfs/README.md) | level by level with the tutorial queue | O(V + E) | O(V + E) |
| Depth-first search | [dfs](dfs/README.md) | recursive pre-order in adjacency order | O(V + E) | O(V + E) |
| Cycle detection | `cycledetection/` (coming) | DFS colours (directed) / parent check (undirected) | O(V + E) | O(V) |
| Connected components | `connectedcomponents/` (coming) | label each component by repeated traversal | O(V + E) | O(V) |
| Bipartite check | `bipartitecheck/` (coming) | two-colour with BFS | O(V + E) | O(V) |
