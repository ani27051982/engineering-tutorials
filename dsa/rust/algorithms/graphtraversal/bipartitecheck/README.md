# Bipartite check (Rust)

`is_bipartite` and `bipartite_coloring` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphtraversal_bipartitecheck`.

```bash
cd dsa/rust
cargo run --example graphtraversal_bipartitecheck    # or: make run EXAMPLE=graphtraversal_bipartitecheck
```

## What it is

A graph is **bipartite** when its vertices can be split into two groups with every edge going
between the groups, which is the same as colouring each vertex 0 or 1 so that no edge joins two
equal colours. A graph is bipartite exactly when it has no cycle of odd length (a self-loop is an
odd cycle of length 1).

## How it works

1. Build undirected adjacency lists (weights ignored).
2. For each uncoloured vertex in ascending order: colour it 0 and BFS (tutorial `Queue`). Each
   uncoloured neighbour gets the opposite colour of the vertex being expanded.
3. A neighbour that already has the **same** colour proves an odd cycle: return `None`.
4. If every component colours cleanly, return the colouring.

**Canonical form**: the smallest vertex of each component gets colour 0. A connected bipartite
graph has exactly two colourings (swap all colours), so this rule pins down one of them whatever
the traversal order, and implementations in every language agree.

```
edges (3,2) (2,1) (1,0): start at 0 → 0:0, 1:1, 2:0, 3:1  → [0, 1, 0, 1]
triangle (0,1) (1,2) (2,0): 0:0, 1:1, 2:1, then edge 1–2 joins two 1s → None
```

## Complexity

| | |
|---|---|
| Time | O(V + E) |
| Extra space | O(V + E) |

## When to use it

Two-sided matching problems (jobs and workers, students and projects), scheduling with "these two
must differ" constraints, checking that a conflict graph can be split in two, and as a quick
odd-cycle test.

## Usage

```rust
use dsa::algorithms::graphtraversal::bipartitecheck::{bipartite_coloring, is_bipartite};

let k23 = [(0, 2), (0, 3), (0, 4), (1, 2), (1, 3), (1, 4)];
assert_eq!(bipartite_coloring(5, &k23)?, Some(vec![0, 0, 1, 1, 1]));
assert!(!is_bipartite(3, &[(0, 1), (1, 2), (2, 0)])?);
assert_eq!(bipartite_coloring::<(usize, usize)>(0, &[])?, Some(vec![])); // empty is bipartite
```

The shared fixtures write "not bipartite" as `[]`; Rust's `Option` keeps that apart from the
valid empty colouring of a graph with no vertices.

## Common mistakes

* Colouring only the component of vertex 0: an odd cycle elsewhere is missed (named bug
  `bipartite_check_visits_every_component`).
* Forgetting self-loops (a vertex adjacent to itself can never differ from itself).
* Expecting one specific colouring without a canonical rule.

## Related lessons

[bfs](../bfs/README.md), [connectedcomponents](../connectedcomponents/README.md),
[cycledetection](../cycledetection/README.md).
