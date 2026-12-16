# Graph traversal

All lessons take plain inputs (`n`, `edges`, `directed`, `source`) and build
adjacency lists with [`../graphutil`](../graphutil/README.md).

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Breadth-first search | [bfs](bfs/README.md) | level by level with the tutorial queue | O(V + E) | O(V + E) |
| Depth-first search | [dfs](dfs/README.md) | recursive pre-order in adjacency order | O(V + E) | O(V + E) |
| Cycle detection | [cycledetection](cycledetection/README.md) | `hasCycle`: DFS colours (directed) / skip the arrival edge (undirected) | O(V + E) | O(V + E) |
| Connected components | [connectedcomponents](connectedcomponents/README.md) | `connectedComponents`: BFS from each unvisited vertex, normalised output | O(V + E) | O(V + E) |
| Bipartite check | [bipartitecheck](bipartitecheck/README.md) | `isBipartite`, `bipartiteColoring`: two-colour with BFS, smallest vertex gets 0 | O(V + E) | O(V + E) |

Every function validates its input first (`RangeError` for a bad `n`, edge
endpoint or source), keeps parallel edges and self-loops (multigraph) and
ignores weights.
