# Shortest path

Distances use `UNREACHABLE` (-1, from [`../graphutil`](../graphutil/README.md)) for vertices the source cannot reach.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Dijkstra | [dijkstra](dijkstra/README.md) | binary heap, lazy deletion; weights >= 0 | O((V + E) log V) | O(V + E) |
| Bellman-Ford | `bellmanford/` (coming) | relax every edge V-1 times; negative weights, cycle detection | O(V E) | O(V) |
| Floyd-Warshall | `floydwarshall/` (coming) | all pairs via intermediate vertices | O(V^3) | O(V^2) |
| A* | `astar/` (coming) | Dijkstra guided by an admissible heuristic | O(E log V) typical | O(V) |
