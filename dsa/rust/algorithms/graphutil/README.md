# Graph utilities (Rust, support code)

Not a lesson: shared plumbing for every graph algorithm in `graphtraversal/`, `shortestpath/`,
`graphordering/` and `minimumspanningtree/`. The graph *data structure* lesson (adjacency list vs
matrix) is `datastructures/graph/`.

## Plain inputs

Graph algorithms take `n` (vertices `0..n`), `edges` as a slice of `(u, v)` or `(u, v, weight)`
tuples, a `directed` flag where it matters, and a `source` where it matters:

```rust
use dsa::algorithms::graphtraversal::bfs::bfs;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;

let order = bfs(4, &[(0, 1), (0, 2), (1, 3)], false, 0)?;
let dist = dijkstra(3, &[(0, 1, 4), (1, 2, 1)], true, 0)?;
```

## API ([`mod.rs`](mod.rs))

| Item | Purpose |
|---|---|
| `trait Edge` | `endpoints() -> (usize, usize)` and `weight() -> u64`; implemented for `(usize, usize)` (weight 1) and `(usize, usize, u64)` |
| `weighted_adjacency(n, edges, directed)` | `Vec<Vec<(usize, u64)>>` |
| `adjacency(n, edges, directed)` | `Vec<Vec<usize>>` (weights dropped) |
| `check_vertex(vertex, n)` | `Err(DsaError::VertexOutOfRange)` unless `vertex < n` |

Both builders return `Err(DsaError::VertexOutOfRange)` for an edge outside `0..n`.

## The two ordering rules (all languages)

1. `adjacency[u]` keeps edges in input order: never sort or de-duplicate them.
2. An undirected edge is appended to both endpoints' lists at the moment it is read.

Those rules fix which neighbour a traversal visits first, which is what makes BFS/DFS orders equal
across languages and the shared fixtures possible.
