# Shortest paths

Plain inputs as in every graph lesson: `n`, `edges` (`[u, v]` weight 1, or
`[u, v, w]`), `directed`, `source`. Adjacency lists come from
[`../graphutil`](../graphutil/README.md). Unreachable vertices get distance `-1`.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [dijkstra](dijkstra/README.md) | ready | `dijkstra(n, edges, directed, source)`: single source, non-negative weights, binary heap | O((V + E) log V) | O(V + E) |
| bellmanford | coming | single source, negative weights allowed, detects negative cycles | O(V · E) | O(V) |
| floydwarshall | coming | all pairs by allowing intermediate vertices one at a time | O(V³) | O(V²) |
| astar | coming | single pair, Dijkstra guided by an admissible heuristic | O(E log V) worst | O(V) |

## Usage
```python
from algorithms.shortestpath.dijkstra import dijkstra

assert dijkstra(3, [[0, 1, 4], [0, 2, 1], [2, 1, 2]], directed=True, source=0) == [0, 3, 1]
```
