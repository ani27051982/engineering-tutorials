# Graph traversal (Go)

Algorithms that walk a graph given as plain inputs (`n`, `edges`,
`directed`, `source`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Breadth-first search | [`bfs/`](bfs/README.md) | level by level on the tutorial queue | O(V + E) | O(V + E) |
| Depth-first search | [`dfs/`](dfs/README.md) | recursive pre-order, neighbours in edge order | O(V + E) | O(V + E) |
| Cycle detection | [`cycledetection/`](cycledetection/README.md) | directed: three-colour DFS; undirected: DFS skipping only the arrival edge | O(V + E) | O(V + E) |
| Connected components | [`connectedcomponents/`](connectedcomponents/README.md) | BFS from every unseen vertex, edges undirected, normalised groups | O(V + E) | O(V + E) |
| Bipartite check | [`bipartitecheck/`](bipartitecheck/README.md) | BFS 2-colouring, smallest vertex of each component gets 0 | O(V + E) | O(V + E) |

Groups of vertices (components) are returned in the normalised form of
[`../graphutil/groups`](../graphutil/groups/README.md): each group sorted,
groups ordered by their smallest vertex.
