# Graphs: BFS, DFS, Dijkstra, topological sort

## Concept
`Graph(n, directed)` has vertices `0..n-1` and stores **adjacency lists**:
`adj[u]` is a list of `(v, weight)` in the order edges were added. An undirected
edge is appended to both endpoints' lists at insertion time. Keeping insertion
order makes traversal output deterministic and identical across languages.

| Method | What it does | Time | Space |
|---|---|---|---|
| `add_edge(u, v, w=1)` | add `u -> v` (and `v -> u` if undirected) | O(1) | |
| `bfs(s)` | visit nearest-first, using the tutorial `Queue` | O(V + E) | O(V) |
| `dfs(s)` | pre-order, neighbours in adjacency order | O(V + E) | O(V) |
| `dijkstra(s)` | shortest distances, `-1` if unreachable (binary heap) | O((V + E) log V) | O(V + E) |
| `topological_sort()` | Kahn's algorithm, `[]` if there is a cycle | O(V + E) | O(V) |

### Python-specific notes
* **BFS** imports `datastructures.queue.Queue`: the lessons build on each other.
* **DFS** is defined recursively, but CPython stops at ~1000 frames. We simulate
  the call stack with a stack of neighbour *iterators*, which yields exactly the
  recursive order and handles long paths (named regression test).
* **Dijkstra** uses `heapq` with lazy deletion (push duplicates, skip stale pops).
* **Kahn** seeds a FIFO queue with zero in-degree vertices in ascending id, so the
  order is unique.

## When to use which
* Fewest edges / hops, level order: BFS.
* Reachability, cycle detection, connected components, back-tracking: DFS.
* Weighted shortest paths with **non-negative** weights: Dijkstra (negative weights → Bellman-Ford).
* Ordering tasks with dependencies (build systems, course schedules): topological sort.

## Usage
```python
from algorithms.graph import Graph

g = Graph(5, directed=True)
for u, v, w in [(0, 1, 4), (0, 2, 1), (2, 1, 2), (1, 3, 1), (3, 4, 3)]:
    g.add_edge(u, v, w)
assert g.dijkstra(0) == [0, 3, 1, 4, 7]
assert g.bfs(0) == [0, 1, 2, 3, 4]
assert g.topological_sort() == [0, 2, 1, 3, 4]
```

## Common mistakes
* Marking a vertex visited when it is **dequeued** instead of enqueued: it gets enqueued many times.
* Iterating neighbours in a set or dict with no defined order: traversals stop being reproducible.
* Running Dijkstra with negative weights (this implementation raises `ValueError`).
* Forgetting stale heap entries in lazy Dijkstra (`if d != dist[u]: continue`).
* Treating a partial Kahn order as valid: if not all vertices were output there is a cycle.
