# Shortest paths (Go)

Shortest-path algorithms on graphs given as plain inputs (`n`, `edges` of
`[u, v]` or `[u, v, w]`, `directed`, `source`); adjacency lists come from
[`../graphutil`](../graphutil/README.md). Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Dijkstra | [`dijkstra/`](dijkstra/README.md) | single source, non-negative weights, binary heap; -1 = unreachable | O((V + E) log E) | O(V + E) |
| Bellman-Ford | `bellmanford/` | coming | | |
| Floyd-Warshall | `floydwarshall/` | coming | | |
| A* | `astar/` | coming | | |
