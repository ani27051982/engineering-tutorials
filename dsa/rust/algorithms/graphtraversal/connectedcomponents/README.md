# Connected components (Rust)

`connected_components` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphtraversal_connectedcomponents`.

```bash
cd dsa/rust
cargo run --example graphtraversal_connectedcomponents    # or: make run EXAMPLE=graphtraversal_connectedcomponents
```

## What it is

In an undirected graph, two vertices are in the same connected component when some path joins
them. The components partition the vertices: every vertex is in exactly one, and an isolated
vertex is a component by itself.

## How it works

1. Build undirected adjacency lists ([`graphutil`](../../graphutil/README.md)); edge direction and
   weights are ignored.
2. For `start = 0, 1, …, n − 1`: if `start` has not been reached yet, run a BFS from it with the
   tutorial `Queue` (vertices are marked when enqueued, so none enters twice). Every vertex the
   BFS reaches is one component.
3. **Normalise**: sort each component; the list of components is already ordered by smallest
   vertex, because each BFS starts at the smallest vertex not reached so far.

```
n = 6, edges (5,3) (4,0) (0,2) (1,5)
start 0 → {0, 4, 2} → [0, 2, 4]
start 1 → {1, 5, 3} → [1, 3, 5]
```

## Complexity

| | |
|---|---|
| Time | O(V + E) for the BFS passes, plus O(V log V) to sort the components |
| Extra space | O(V + E) |

## When to use it

Clustering ("which accounts belong together"), counting islands, checking connectivity before
running an algorithm that needs it, and computing `n − components` (the number of edges in a
spanning forest). For a graph that keeps receiving edges, union-find answers the same question
incrementally.

## Usage

```rust
use dsa::algorithms::graphtraversal::connectedcomponents::connected_components;

let edges = [(5, 3), (4, 0), (0, 2), (1, 5)];
assert_eq!(connected_components(6, &edges)?, vec![vec![0, 2, 4], vec![1, 3, 5]]);
assert_eq!(connected_components(3, &[(1, 1)])?, vec![vec![0], vec![1], vec![2]]);
```

## Common mistakes

* Treating edges as directed: `(1, 0)` must also connect 0 to 1.
* Forgetting isolated vertices (no edges at all) as singleton components.
* Comparing unnormalised outputs from two implementations: traversal order differs, the set of
  components does not.

## Related lessons

[bfs](../bfs/README.md), [bipartitecheck](../bipartitecheck/README.md),
[kosaraju](../../graphordering/kosaraju/README.md) (the directed version: strongly connected
components), [kruskal](../../minimumspanningtree/kruskal/README.md).
