# Kruskal's minimum spanning tree (Rust)

`kruskal` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `minimumspanningtree_kruskal`.

```bash
cd dsa/rust
cargo run --example minimumspanningtree_kruskal    # or: make run EXAMPLE=minimumspanningtree_kruskal
```

## What it is

A minimum spanning tree (MST) of a connected, undirected, weighted graph is a set of `V − 1` edges
that connects every vertex with the smallest possible total weight. Kruskal builds it edge by
edge, cheapest first, refusing any edge that would close a cycle. On a disconnected graph it
returns a minimum spanning **forest** (one tree per component, `V − components` edges).

## How it works

1. Validate every endpoint (`DsaError::VertexOutOfRange`).
2. Sort the edges by weight with a **stable** sort (the lesson's own `merge_sort_by_key`), so equal
   weights keep their input order and the result is deterministic.
3. Start a union-find with every vertex in its own set.
4. For each edge `(u, v, w)` in that order: if `find(u) != find(v)`, accept the edge (exactly as
   given, orientation unchanged) and `union` the two sets; otherwise skip it, because `u` and `v`
   are already connected and the edge would close a cycle. A self-loop always has
   `find(u) == find(u)`, so it is never accepted, even with a negative weight.
5. Stop early once `V − 1` edges are accepted.

The union-find (private to this lesson) uses union by rank and path compression, so each
operation is effectively constant time (O(α(V))).

Why it is correct (cut property): when an edge is accepted it is the cheapest edge crossing the
cut between its endpoint's tree and the rest of the graph, and such an edge always belongs to
some MST.

```
edges by weight: (0,1,2) (1,2,3) (1,4,5) (0,3,6) (2,4,7) (1,3,8) (3,4,9)
accept (0,1) (1,2) (1,4) (0,3) → 4 edges = V − 1, total 16; (2,4) etc. would close cycles
```

## Complexity

| | |
|---|---|
| Time | O(E log E) for the sort + O(E α(V)) for the union-find |
| Extra space | O(V + E) (the sorted copy and the union-find) |

## When to use it

Sparse graphs given as an edge list, networks to wire up at minimum cost, clustering (stop
before the last `k − 1` merges to get `k` clusters). On a dense graph given as adjacency lists,
Prim avoids sorting all edges.

## Usage

```rust
use dsa::algorithms::minimumspanningtree::kruskal::kruskal;

let edges = [(0, 1, 2), (0, 3, 6), (1, 2, 3), (1, 3, 8), (1, 4, 5), (2, 4, 7), (3, 4, 9)];
let tree = kruskal(5, &edges)?;
assert_eq!(tree, vec![(0, 1, 2), (1, 2, 3), (1, 4, 5), (0, 3, 6)]);
assert_eq!(tree.iter().map(|e| e.2).sum::<i64>(), 16);
```

## Common mistakes

* An unstable sort: on equal weights the chosen edges change from run to run (named bug
  `kruskal_sort_is_stable_on_ties`).
* Accepting a negative self-loop because it is "cheap" (named bug
  `mst_never_accepts_a_negative_self_loop`).
* Union-find without path compression or rank: a long chain makes `find` O(V).
* Assuming the graph is connected and stopping only at `V − 1` edges: fine as an early exit, but
  the loop must also end when the edges run out.

## Related lessons

[prim](../prim/README.md) (same total, different method),
[mergesort](../../sorting/mergesort/README.md) (the stable sort used here),
[connectedcomponents](../../graphtraversal/connectedcomponents/README.md),
[disjoint set](../../../datastructures/disjointset/README.md) (the union-find data structure).
