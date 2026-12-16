# Shortest paths

Plain inputs as in every graph lesson: `n`, `edges` (`[u, v]` weight 1, or
`[u, v, w]`), `directed`, `source`. Adjacency lists come from
[`../graphutil`](../graphutil/README.md). Dijkstra marks unreachable vertices
with `-1`; Bellman-Ford and Floyd-Warshall use `None`, because with negative
weights `-1` is a real distance.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [dijkstra](dijkstra/README.md) | ready | `dijkstra(n, edges, directed, source)`: single source, non-negative weights, binary heap | O((V + E) log V) | O(V + E) |
| [bellmanford](bellmanford/README.md) | ready | `bellman_ford(n, edges, directed, source)`: negative weights allowed, detects reachable negative cycles | O(V · E) | O(V + E) |
| [floydwarshall](floydwarshall/README.md) | ready | `floyd_warshall(n, edges, directed)`: all pairs, intermediate vertices one at a time | O(V³) | O(V²) |
| [astar](astar/README.md) | ready | `astar_grid(grid, start, goal)`: one pair on a grid, Dijkstra guided by Manhattan distance | O(RC log RC) | O(RC) |

## Choosing
* Non-negative weights, one source: Dijkstra. Unit weights: plain BFS.
* Negative weights or negative-cycle detection: Bellman-Ford.
* Every pair on a small dense graph: Floyd-Warshall.
* One target with a good admissible heuristic (maps, grids): A*.

## Usage
```python
from algorithms.shortestpath.bellmanford import bellman_ford
from algorithms.shortestpath.dijkstra import dijkstra

assert dijkstra(3, [[0, 1, 4], [0, 2, 1], [2, 1, 2]], directed=True, source=0) == [0, 3, 1]
assert bellman_ford(3, [[0, 1, 4], [0, 2, 1], [2, 1, 2]], directed=True, source=0) == [0, 3, 1]
```
