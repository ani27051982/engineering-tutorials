# Shortest path

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Dijkstra | [dijkstra](dijkstra/README.md) | binary heap, lazy deletion; weights >= 0; -1 = unreachable | O((V + E) log V) | O(V + E) |
| Bellman-Ford | [bellmanford](bellmanford/README.md) | relax every arc up to V-1 rounds; negative weights; reachable negative cycle → error; `null` = unreachable | O(V E) | O(V + E) |
| Floyd-Warshall | [floydwarshall](floydwarshall/README.md) | all pairs, k outermost; any negative cycle → error; `null` = unreachable | O(V^3) | O(V^2) |
| A* | [astar](astar/README.md) | `astarGrid`: grid path length with a Manhattan heuristic; -1 = no path | O(RC log RC) | O(RC) |

## "No path" markers
- Dijkstra uses `UNREACHABLE` (-1, from [`../graphutil`](../graphutil/README.md)): with
  non-negative weights a real distance is never negative.
- Bellman-Ford and Floyd-Warshall use `null`, because -1 is a real distance once weights can be negative.
- A negative cycle throws `NegativeCycleError` (exported from `bellmanford`, a subclass of `RangeError`).

## Which one
- Non-negative weights, one source: Dijkstra. Unit weights: plain BFS.
- Negative weights, one source: Bellman-Ford.
- All pairs on a small or dense graph: Floyd-Warshall.
- One source, one known goal, a good distance estimate: A*.
