# Floyd-Warshall

## What it is
**All-pairs** shortest paths by dynamic programming: allow intermediate
vertices one at a time. Handles negative weights; rejects negative cycles.

```python
floyd_warshall(n: int, edges: Iterable[Edge], directed: bool) -> list[list[int | None]]
```

`d[i][j]` is the shortest distance from `i` to `j`, `None` if unreachable, and
`d[i][i] = 0`. Raises `ValueError` if there is a negative cycle **anywhere**.

## How it works
1. `d[i][i] = 0`, everything else unknown (+∞).
2. Each edge: `d[u][v] = min(d[u][v], w)` (and `d[v][u]` if undirected).
   Parallel edges keep the cheapest; a positive self-loop never beats 0.
3. For `k = 0 .. n−1` (**outermost**), for all `i`, `j`:
   `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`, treating unknown as +∞.
4. If any `d[i][i] < 0`, a negative cycle exists: error for the whole call.

Invariant: after round `k`, `d[i][j]` is the shortest path from `i` to `j`
whose intermediate vertices all lie in `0..k`. Round `k` only needs `d[i][k]`
and `d[k][j]`, which round `k` itself does not change, so one matrix suffices.

## Complexity
| Time | Space |
|---|---|
| O(V³) | O(V²) |

## When to use it
* Small dense graphs where you need every pair (V up to a few hundred).
* Transitive closure (with booleans), detecting negative cycles anywhere.
* Large sparse graphs: run Dijkstra (or Johnson's algorithm) from every vertex instead.

## Usage
```python
from algorithms.shortestpath.floydwarshall import floyd_warshall

edges = [[0, 1, 5], [0, 3, 10], [1, 2, 3], [2, 3, 1]]
assert floyd_warshall(4, edges, directed=True)[0] == [0, 5, 8, 9]
assert floyd_warshall(2, [[0, 1, 7]], directed=False) == [[0, 7], [7, 0]]
```

## Common mistakes
* Putting `k` in an inner loop: `d[i][k]` is used before it is final; answers are wrong.
* Using `float("inf")` and adding two infinities, or adding to `None`; skip unknown entries.
* Overwriting with the last parallel edge instead of the cheapest.
* Initialising `d[u][u]` from a positive self-loop instead of 0.

## How to run
Run the demo in `main()` at the end of `floyd_warshall.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.shortestpath.floydwarshall.floyd_warshall
```

## Related lessons
[dijkstra](../dijkstra/README.md), [bellmanford](../bellmanford/README.md).
