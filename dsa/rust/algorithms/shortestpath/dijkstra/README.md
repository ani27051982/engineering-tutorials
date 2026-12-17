# Dijkstra's algorithm (Rust)

`dijkstra` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `shortestpath_dijkstra`.

```bash
cd dsa/rust
cargo run --example shortestpath_dijkstra    # or: make run EXAMPLE=shortestpath_dijkstra
```

## What it is

Single-source shortest paths in a graph with **non-negative** edge weights. It settles vertices
in increasing order of distance: the unsettled vertex with the smallest tentative distance cannot
be improved later, because every other route to it would pass through something at least as far
away and then add a non-negative weight.

## How it works

1. Build weighted adjacency lists (`graphutil::weighted_adjacency`). `(u, v)` edges weigh 1.
2. `distance[source] = Some(0)`, every other distance `None`; push `(0, source)` on a min-heap
   (`BinaryHeap` of `Reverse`).
3. Pop the smallest `(d, u)`. If `d` is larger than the best known `distance[u]`, the entry is
   stale: skip it ("lazy deletion" instead of decrease-key).
4. Otherwise **relax** each edge `u → v` of weight `w`: if `d + w` beats `distance[v]`, store it
   and push `(d + w, v)`.
5. When the heap is empty, `distance[v]` is the shortest distance, or `None` if `v` is
   unreachable (`-1` in the fixtures).

## Complexity

| | |
|---|---|
| Time | O((V + E) log V) with a binary heap |
| Extra space | O(V + E): the heap can hold one entry per relaxation |

## When to use it

Road and network routing, game maps, any "cheapest path" with non-negative costs. Use BFS when all
weights are equal, Bellman-Ford when weights can be negative, Floyd-Warshall for all pairs on small
dense graphs.

## Usage

```rust
use dsa::algorithms::shortestpath::dijkstra::dijkstra;

let edges = [(0, 1, 4), (0, 2, 1), (2, 1, 2), (1, 3, 1), (2, 3, 5), (3, 4, 3)];
assert_eq!(dijkstra(5, &edges, true, 0)?, vec![Some(0), Some(3), Some(1), Some(4), Some(7)]);
```

## Common mistakes

* Negative weights: the result is silently wrong (weights are `u64` here, so they cannot occur).
* Treating weight 0 as "no edge" (guarded by `dijkstra_handles_zero_weight_edges`).
* Not skipping stale heap entries: still correct, but much slower on dense graphs.
* Marking a vertex done when it is *pushed* instead of when it is *popped*.
* Using `i32`/`u32` sums that overflow on long paths; this version saturates at `u64::MAX`.
