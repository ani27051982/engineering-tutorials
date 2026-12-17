# Breadth-first search (Rust)

`bfs` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphtraversal_bfs`.

```bash
cd dsa/rust
cargo run --example graphtraversal_bfs    # or: make run EXAMPLE=graphtraversal_bfs
```

## What it is

Explores a graph in "rings" around a source: the source, then everything one edge away, then two
edges away, and so on. The order in which BFS reaches vertices is by number of edges from the
source, which is why it finds shortest paths in unweighted graphs.

## How it works

1. Build adjacency lists from `n` and `edges` (`graphutil::adjacency`), keeping input order.
2. Mark the source as seen and enqueue it on the tutorial `Queue` (`datastructures/queue`).
3. While the queue is not empty: dequeue `u` and append it to the output; for each neighbour `v`
   of `u` in adjacency order, if `v` is unseen, **mark it now** and enqueue it.
4. Return the output: only vertices reachable from the source appear.

## Complexity

| | |
|---|---|
| Time | O(V + E): each vertex is enqueued once, each adjacency list scanned once |
| Extra space | O(V) for the seen marks and the queue (plus O(V + E) adjacency lists) |

## When to use it

Fewest-edges paths in unweighted graphs, level-order processing, "spreading" processes (infection,
flood fill, social distance), testing bipartiteness, finding everything within k hops.

## Usage

```rust
use dsa::algorithms::graphtraversal::bfs::bfs;

let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
assert_eq!(bfs(6, &edges, false, 0)?, vec![0, 1, 2, 3, 4, 5]);
assert_eq!(bfs(3, &[(1, 0)], true, 0)?, vec![0]); // 1 is not reachable from 0
```

Out-of-range `source` or edge endpoints return `Err(DsaError::VertexOutOfRange)`.

## Common mistakes

* Marking vertices as seen when they are **dequeued**: a vertex can then be queued twice and
  appear twice (guarded by `bfs_marks_vertices_when_enqueued_not_when_dequeued`).
* Using a stack instead of a queue: that is a (non-recursive) DFS, not BFS.
* Sorting adjacency lists, which changes the order and breaks the shared fixtures.
* Forgetting the reverse edge for undirected graphs.
