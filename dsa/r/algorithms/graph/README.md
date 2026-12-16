# Graphs (R)

Files: [`graph.R`](graph.R) (class `Graph`), [`min_heap.R`](min_heap.R)
(class `MinHeap`, used by Dijkstra)

## Concept
A graph on vertices `0..n-1` stored as **adjacency lists**: for each vertex,
the targets (and weights) of its outgoing edges in insertion order. An
undirected edge is added to both endpoints' lists.

* **BFS** visits vertices in order of distance (in edges) from the source,
  using the tutorial `Queue` from `datastructures/queue`.
* **DFS** goes as deep as possible before backtracking (pre-order). It gives
  exactly the order of the textbook recursive version, but keeps the call
  frames on the tutorial `Stack` because R's call stack is shallow.
* **Dijkstra** computes shortest path lengths with non-negative weights using
  a binary min-heap with *lazy deletion*. Unreachable vertices get `-1`.
* **Topological sort** (Kahn's algorithm) repeatedly removes a vertex with no
  incoming edges, seeding a FIFO queue with zero in-degree vertices in
  ascending id. A cycle leaves vertices behind, so the result is empty.

## When to use
BFS: fewest hops, levels, unweighted shortest paths. DFS: reachability,
cycle detection, components. Dijkstra: weighted shortest paths (no negative
edges; use Bellman-Ford then). Topological sort: ordering tasks with
dependencies (build systems, course prerequisites).

## Complexity (V vertices, E edges)
| Operation | Time | Space |
|---|---|---|
| `bfs`, `dfs`, `topological_sort` | O(V + E) | O(V) |
| `dijkstra` | O((V + E) log V) | O(V + E) |
| `MinHeap` `push`/`pop` | O(log n) | |

## API
| Method | Returns |
|---|---|
| `Graph$new(n, directed = FALSE)` | graph with no edges |
| `add_edge(u, v, w = 1)` | `NULL`; bad vertex → `tutorial_index_error` |
| `neighbors(u)` | integer vector of targets |
| `bfs(source)`, `dfs(source)` | integer vector in visit order |
| `dijkstra(source)` | numeric vector of distances, `-1` = unreachable |
| `topological_sort()` | integer vector, or `integer(0)` if there is a cycle (directed graphs only) |
| `MinHeap$new()`, `push(key, value)`, `pop()`, `peek()`, `size()`, `is_empty()` | `pop`/`peek` return `list(key, value)` |

## Usage
```r
source("load_all.R")
g <- Graph$new(5, directed = TRUE)
g$add_edge(0, 1, 4); g$add_edge(0, 2, 1); g$add_edge(2, 1, 2); g$add_edge(1, 3, 1)
g$bfs(0)               # 0 1 2 3
g$dfs(0)               # 0 1 3 2
g$dijkstra(0)          # 0 3 1 4 -1
g$topological_sort()   # 0 4 2 1 3 (4 has no edges, so it is ready at the start)
```

## Common mistakes
* Marking a vertex as seen when it is *dequeued* instead of *enqueued* in BFS:
  vertices get queued many times.
* Iterative DFS that pushes all neighbours at once: it visits in a different
  order from the recursive version. The frame (vertex, next index) approach
  matches it exactly.
* Dijkstra with negative weights, or without skipping stale heap entries.
* Topological sort on an undirected graph (rejected here) or forgetting that
  a cycle makes it impossible.
* Growing result vectors with `c(order, v)` in a loop: O(V²) in R. Preallocate.
