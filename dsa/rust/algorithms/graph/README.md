# Graphs (Rust)

`Graph` in [`mod.rs`](mod.rs): BFS, DFS, Dijkstra and topological sort.

## Concept

Vertices are `0..n`. Edges are stored as **adjacency lists**: `adjacency[u]` holds
`(v, weight)` for every edge leaving `u`, **in insertion order**, and an undirected edge is
added to both lists when it is inserted. That order decides which neighbour is visited first,
so all six languages produce the same BFS/DFS orders.

* **BFS** explores level by level with a FIFO queue (the tutorial `Queue` from
  `datastructures/queue`). Vertices are marked *when enqueued*.
* **DFS** is recursive pre-order: visit a vertex, then each unvisited neighbour in order.
* **Dijkstra** finds shortest weighted distances with a min-heap (`BinaryHeap` + `Reverse`)
  and "lazy deletion" (stale heap entries are skipped when popped). Weights are `u64`, so
  they can never be negative, which Dijkstra requires.
* **Topological sort** (Kahn's algorithm) repeatedly removes a vertex with in-degree 0. The
  FIFO queue is seeded with zero in-degree vertices in ascending id order, making the output
  deterministic. If some vertex is never freed there is a cycle, and the result is empty.

## When to use it

BFS: fewest edges between two vertices, level order, "spreading" processes. DFS: reachability,
cycle detection, connected components. Dijkstra: road maps, network routing (non-negative
weights). Topological sort: build systems, course prerequisites, task scheduling.

## Complexity

| Algorithm | Time | Space |
|---|---|---|
| `bfs`, `dfs` | O(V + E) | O(V) |
| `dijkstra` | O((V + E) log V) | O(V + E) for the heap |
| `topological_sort` | O(V + E) | O(V) |

## API

```rust
impl Graph {
    pub fn new(vertex_count: usize, directed: bool) -> Self;
    pub fn add_edge(&mut self, u: usize, v: usize) -> Result<(), DsaError>;            // weight 1
    pub fn add_weighted_edge(&mut self, u: usize, v: usize, w: u64) -> Result<(), DsaError>;
    pub fn neighbours(&self, u: usize) -> Result<&[(usize, u64)], DsaError>;
    pub fn bfs(&self, source: usize) -> Result<Vec<usize>, DsaError>;
    pub fn dfs(&self, source: usize) -> Result<Vec<usize>, DsaError>;
    pub fn dijkstra(&self, source: usize) -> Result<Vec<Option<u64>>, DsaError>; // None = unreachable (-1 in fixtures)
    pub fn topological_sort(&self) -> Vec<usize>;                                // empty on a cycle
}
```

Rust has no default arguments, so the fixtures' `add_edge(u, v, w = 1)` is two methods.
An out-of-range vertex is `DsaError::VertexOutOfRange`.

## Usage

```rust
use dsa::algorithms::graph::Graph;

let mut g = Graph::new(5, true);
for (u, v, w) in [(0, 1, 4), (0, 2, 1), (2, 1, 2), (1, 3, 1), (3, 4, 3)] {
    g.add_weighted_edge(u, v, w)?;
}
assert_eq!(g.bfs(0)?, vec![0, 1, 2, 3, 4]);
assert_eq!(g.dijkstra(0)?, vec![Some(0), Some(3), Some(1), Some(4), Some(7)]);
assert_eq!(g.topological_sort(), vec![0, 2, 1, 3, 4]);
```

## Common mistakes

* Marking BFS vertices as seen when *dequeued*: a vertex can be queued twice
  (guarded by `bfs_marks_vertices_when_enqueued_not_when_dequeued`).
* Sorting or de-duplicating adjacency lists, which changes the visit order.
* Using Dijkstra with negative weights (use Bellman-Ford instead).
* Forgetting to skip stale heap entries, which is still correct but much slower.
* Treating a partial Kahn order as a result instead of reporting the cycle.
