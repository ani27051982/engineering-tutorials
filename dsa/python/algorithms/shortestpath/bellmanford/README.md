# Bellman-Ford

## What it is
Single-source shortest paths that **allow negative edge weights** and detect
negative cycles reachable from the source.

```python
bellman_ford(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int | None]
```

`dist[v]` is the shortest distance, or `None` if `v` is unreachable (`-1` is a
real distance here, so it cannot mean "unreachable" as it does in Dijkstra).
Raises `ValueError` if a negative cycle is reachable from `source`.

## How it works
1. Turn edges into **arcs** in edge order: `u → v`, plus `v → u` for an
   undirected edge. (So a negative undirected edge is itself a negative cycle `u → v → u`.)
2. `dist[source] = 0`, all others unknown.
3. Repeat up to `n − 1` rounds: relax every arc `u → v` (if `dist[u] + w`
   beats `dist[v]`, store it), **skipping arcs whose tail is still unknown**.
   Stop early after a round with no change.
4. One extra round: if anything still improves, a negative cycle is reachable → error.

Invariant: after round `k`, `dist[v]` is no worse than the best path to `v`
with at most `k` edges. Shortest simple paths have at most `n − 1` edges. A
negative cycle that the source cannot reach is never relaxed and is ignored.

## Complexity
| Time | Space |
|---|---|
| O(V · E) (O(E) best case with early exit) | O(V + E) |

## When to use it
* Graphs with negative weights (currency arbitrage, some cost models).
* Detecting negative cycles.
* Distributed routing (distance-vector protocols such as RIP are Bellman-Ford).
* Non-negative weights: Dijkstra is much faster.

## Usage
```python
from algorithms.shortestpath.bellmanford import bellman_ford

edges = [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]]
assert bellman_ford(4, edges, directed=True, source=0) == [0, 4, 1, 3]
assert bellman_ford(3, [[0, 1, -1]], directed=True, source=0) == [0, -1, None]
```

## Common mistakes
* Relaxing from an unreachable vertex ("infinity" + negative weight looks like
  an improvement): unreachable vertices get bogus distances or false cycle reports.
* Doing a single pass: correct only if edges happen to be listed in path order.
* Using `-1` (or a big constant) for "unreachable" when weights can be negative.
* Forgetting that an undirected negative edge is a negative cycle.

## How to run
Run the demo in `main()` at the end of `bellman_ford.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.shortestpath.bellmanford.bellman_ford
```

## Related lessons
[dijkstra](../dijkstra/README.md), [floydwarshall](../floydwarshall/README.md).
