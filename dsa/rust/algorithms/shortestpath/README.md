# Shortest paths (Rust)

Smallest total edge weight from a source (or between all pairs). Each algorithm has its own
folder; all take plain inputs and build adjacency lists with [`graphutil`](../graphutil/README.md).

| Folder | Function | One-line summary | Time | Weights | Status |
|---|---|---|---|---|---|
| [`dijkstra/`](dijkstra/README.md) | `dijkstra` | settle the closest unsettled vertex next (min-heap) | O((V + E) log V) | non-negative | built |
| `bellmanford/` | | relax every edge V − 1 times; detects negative cycles | O(V · E) | any | coming |
| `floydwarshall/` | | all pairs by allowing intermediate vertices one at a time | O(V³) | any, no negative cycle | coming |
| `astar/` | | Dijkstra guided by an admissible heuristic | O(E log V) worst | non-negative | coming |
