# Prim's minimum spanning tree (Rust)

`prim` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `minimumspanningtree_prim`.

```bash
cd dsa/rust
cargo run --example minimumspanningtree_prim    # or: make run EXAMPLE=minimumspanningtree_prim
```

## What it is

Prim grows a single tree from a start vertex, at each step adding the cheapest edge that leaves
the tree. It is Dijkstra's shape with a different key: the weight of one edge instead of the
distance from the source. This "lazy" version keeps candidate edges in a min-heap and throws
away outdated ones when they are popped. On a disconnected graph it restarts and returns a
minimum spanning **forest**.

## How it works

1. Validate every endpoint, then build incidence lists (both directions; self-loops are left out).
2. Put vertex 0 in the tree and push each of its edges as `(w, u, v)` on a min-heap
   (`BinaryHeap<Reverse<_>>`).
3. Pop the cheapest `(w, u, v)`. If `v` is already in the tree the entry is stale (an edge inside
   the tree, or a dearer parallel edge): skip it. Otherwise record `(u, v, w)`, mark `v`, and push
   `v`'s edges to vertices still outside.
4. When the heap is empty, the component is finished: restart from the smallest vertex not yet in
   the forest, until every vertex is in.

Ties are broken by `(w, u, v)`, so when several MSTs exist Prim may choose a different (equally
light) set of edges than Kruskal; the total weight and the edge count are always the same.

## Complexity

| | |
|---|---|
| Time | O(E log E) (each edge is pushed at most twice) |
| Extra space | O(V + E) |

An "eager" Prim with a decrease-key heap gets O(E log V); with an adjacency matrix and no heap,
O(V²), which is best on very dense graphs.

## When to use it

Graphs given as adjacency lists or matrices, dense graphs, or when you want the tree to grow from
a particular vertex. For an edge list on a sparse graph, Kruskal is just as good and simpler.

## Usage

```rust
use dsa::algorithms::minimumspanningtree::prim::prim;

let edges = [(0, 1, 2), (0, 3, 6), (1, 2, 3), (1, 3, 8), (1, 4, 5), (2, 4, 7), (3, 4, 9)];
assert_eq!(prim(5, &edges)?, vec![(0, 1, 2), (1, 2, 3), (1, 4, 5), (0, 3, 6)]);
// Two components: one tree each.
assert_eq!(prim(4, &[(0, 1, 1), (2, 3, 5)])?, vec![(0, 1, 1), (2, 3, 5)]);
```

## Common mistakes

* Growing only from vertex 0: on a disconnected graph the other components are silently missing
  (named bug `prim_spans_every_component`).
* Marking a vertex as "in the tree" when its edge is *pushed* instead of when it is *popped*:
  a dearer edge can then win.
* Accepting self-loops or edges between two tree vertices (the stale check).
* Expecting the same edges as Kruskal when weights tie: only the total is guaranteed.

## Related lessons

[kruskal](../kruskal/README.md), [dijkstra](../../shortestpath/dijkstra/README.md) (same heap
pattern), [heap](../../../datastructures/heap/README.md).
