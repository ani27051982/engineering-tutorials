# Shortest paths (Rust)

Smallest total edge weight from a source, between all pairs, or across a grid. Each algorithm has
its own folder; the graph ones take plain inputs and build adjacency lists with
[`graphutil`](../graphutil/README.md).

| Folder | Function | One-line summary | Time | Weights | Status |
|---|---|---|---|---|---|
| [`dijkstra/`](dijkstra/README.md) | `dijkstra` | settle the closest unsettled vertex next (min-heap) | O((V + E) log V) | non-negative (`u64`) | built |
| [`bellmanford/`](bellmanford/README.md) | `bellman_ford` | relax every edge V − 1 times; one more round detects a reachable negative cycle | O(V · E) | any (`i64`) | built |
| [`floydwarshall/`](floydwarshall/README.md) | `floyd_warshall` | all pairs by allowing intermediate vertices one at a time | O(V³) | any (`i64`), no negative cycle | built |
| [`astar/`](astar/README.md) | `astar_grid` | Dijkstra on a grid guided by the Manhattan-distance heuristic | O(RC log RC) worst | unit moves | built |

## Types and errors

* Dijkstra takes the shared `graphutil::Edge` tuples with `u64` weights, so a negative weight
  cannot even be passed (the fixture case "negative weight is an error" is rejected by the type).
  Bellman-Ford and Floyd-Warshall take `(u, v, w)` with `w: i64`.
* "Unreachable" / "no path" is `None` everywhere (the fixtures write `-1` for Dijkstra and A*,
  and `null` for Bellman-Ford and Floyd-Warshall, where `-1` is a real distance).
* Dijkstra fails with `DsaError`. The other three use
  [`ShortestPathError`](error.rs): `Input(DsaError)` for bad vertices or grids,
  `NegativeCycle`, and `InvalidCell` for an unknown grid character.

## Picking one

* Non-negative weights, one source: Dijkstra. Unit weights: BFS.
* Negative weights or negative-cycle detection: Bellman-Ford.
* Every pair on a small or dense graph: Floyd-Warshall.
* One target and a good distance estimate (maps, games): A*.
