# Graph algorithms (`Graph`)

A graph of vertices `0..n-1` stored as **adjacency lists** (each vertex keeps a list of its
outgoing edges), with breadth-first search, depth-first search, Dijkstra's shortest paths and
Kahn's topological sort.

Adjacency lists keep insertion order, and an undirected edge `u - v` is appended to both lists
when it is added. Traversal orders depend on that, so all six languages in this repo agree.

## When to use which
| Algorithm | Answers | Notes |
|---|---|---|
| `bfs` | visit order by distance in edges; shortest paths in unweighted graphs | uses the tutorial `CircularQueue` |
| `dfs` | visit order going deep first; basis for cycle detection, components | recursive pre-order |
| `dijkstra` | shortest weighted distance from one source | weights must be ≥ 0 |
| `topologicalSort` | an order where every edge goes forward (task scheduling, build order) | directed graphs only |

## Complexity (V vertices, E edges)
| Method | Time | Space |
|---|---|---|
| `addEdge` | O(1) | |
| `bfs`, `dfs`, `topologicalSort` | O(V + E) | O(V) |
| `dijkstra` | O((V + E) log V) with a binary heap | O(V + E) |
| storage | | O(V + E) |

## API
| Method | Behaviour |
|---|---|
| `new Graph(n, directed)` | `n >= 0` vertices |
| `addEdge(u, v)` / `addEdge(u, v, w)` | default weight 1; bad vertex → `IndexOutOfBoundsException` |
| `neighbours(u)` | read-only adjacency list (`Edge(to, weight)`) |
| `bfs(s)`, `dfs(s)` | reachable vertices in visit order |
| `dijkstra(s)` | `long[]` distances, `-1` = unreachable; negative weight → `IllegalStateException` |
| `topologicalSort()` | Kahn's order, ties broken FIFO from ascending ids; `[]` if there is a cycle |

## Usage
```java
Graph g = new Graph(4, true);
g.addEdge(0, 1, 4);
g.addEdge(0, 2, 1);
g.addEdge(2, 1, 2);
g.bfs(0);             // [0, 1, 2]
g.dijkstra(0);        // [0, 3, 1, -1]
g.topologicalSort();  // [0, 3, 2, 1]
```

## Common mistakes
- Marking a vertex as seen when it is *dequeued* in BFS instead of when it is *enqueued*: it
  can be queued many times.
- Running Dijkstra with negative weights (answers are silently wrong; use Bellman-Ford).
- Without lazy deletion, processing stale heap entries again (correct but slow) or, worse,
  trying to "update" an element inside `PriorityQueue`, which does not re-sort it.
- Forgetting that Kahn's algorithm signals a cycle by outputting fewer than V vertices.
- Deep recursion in DFS on very long paths; switch to an explicit stack for huge graphs.
