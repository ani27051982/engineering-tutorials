# Shortest paths (Go)

Shortest-path algorithms on graphs given as plain inputs (`n`, `edges` of
`[u, v]` or `[u, v, w]`, `directed`, `source`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Dijkstra | [`dijkstra/`](dijkstra/README.md) | single source, non-negative weights, binary heap; -1 = unreachable | O((V + E) log E) | O(V + E) |
| Bellman-Ford | [`bellmanford/`](bellmanford/README.md) | single source, negative weights allowed, n-1 relaxation rounds; nil = unreachable; reachable negative cycle is an error | O(V E) | O(V + E) |
| Floyd-Warshall | [`floydwarshall/`](floydwarshall/README.md) | all pairs, k outermost; nil = unreachable; any negative cycle is an error | O(V^3) | O(V^2) |
| A* | [`astar/`](astar/README.md) | one start, one goal on a grid; Manhattan heuristic; -1 = no path | O(RC log RC) | O(RC) |

## Which one?

| Situation | Pick |
|---|---|
| Unweighted graph | BFS (`../graphtraversal/bfs`) |
| One source, non-negative weights | Dijkstra |
| One source, negative weights or negative-cycle detection | Bellman-Ford |
| All pairs on a small dense graph | Floyd-Warshall |
| One start, one goal, a good distance estimate | A* |

`-1` marks "unreachable" only where it cannot be a real distance (Dijkstra,
A*). With negative weights, Bellman-Ford and Floyd-Warshall use `nil` in a
`[]*int` / `[][]*int` instead, which also encodes to JSON `null`.
