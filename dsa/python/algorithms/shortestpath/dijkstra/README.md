# Dijkstra's shortest paths

## What it is
Shortest distance from one source to every vertex of a graph with
**non-negative** edge weights.

```python
dijkstra(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]
```

Returns `dist` where `dist[v]` is the shortest distance, or `-1` if `v` is
unreachable. Edges are `[u, v]` (weight 1) or `[u, v, w]`. Raises `ValueError`
on a negative weight.

## How it works
1. Build adjacency lists; reject negative weights.
2. `dist[source] = 0`, every other distance unknown; push `(0, source)` on a
   binary min-heap (`heapq`).
3. Pop the smallest `(d, u)`. If `d` is larger than the best known `dist[u]`,
   the entry is stale: skip it (*lazy deletion*).
4. Otherwise `d` is final for `u`. **Relax** each edge `u -> v` with weight `w`:
   if `d + w` beats `dist[v]`, store it and push `(d + w, v)`.
5. When the heap is empty, report unknown distances as `-1`.

Why step 4 is safe: every other route to `u` leaves the already settled
vertices through some edge, and with non-negative weights it can only get longer.

## Complexity
O((V + E) log V) time with a binary heap; O(V + E) space (the heap can hold one
entry per relaxation).

## When to use it
* Road networks, routing, any weighted graph with non-negative weights.
* Negative weights: Bellman-Ford. All pairs on small dense graphs: Floyd-Warshall.
  Unweighted: plain BFS is simpler and O(V + E). One target with a good heuristic: A*.

## Usage
```python
from algorithms.shortestpath.dijkstra import dijkstra

edges = [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1], [3, 4, 3]]
assert dijkstra(5, edges, directed=True, source=0) == [0, 3, 1, 4, 7]
```

## Common mistakes
* Running it with negative weights: answers are silently wrong (this version raises `ValueError`).
* Forgetting the stale-entry check: correct but much slower on dense graphs.
* Marking a vertex done when it is **pushed** rather than when it is popped.
* Using `float("inf")` and then returning it: the shared contract uses `-1` for unreachable.

## How to run
Run the demo in `main()` at the end of `dijkstra.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.shortestpath.dijkstra.dijkstra
```
