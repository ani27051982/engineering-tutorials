# Topological sort by DFS finishing order (Rust)

`topological_sort_dfs` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphordering_topologicalsortdfs`.

```bash
cd dsa/rust
cargo run --example graphordering_topologicalsortdfs    # or: make run EXAMPLE=graphordering_topologicalsortdfs
```

## What it is

A topological order of a directed graph lists every vertex before all the vertices it points to
(prerequisites before the things that need them). It exists exactly when the graph has no
directed cycle. This lesson gets it from depth-first search: a vertex *finishes* only after
everything reachable from it has finished, so the reversed finishing order is topological.

## How it works

1. Build adjacency lists (`graphutil::adjacency`, directed; weights ignored).
2. Colour every vertex WHITE (unseen). For `s = 0, 1, …, n − 1` still WHITE, run a DFS:
   * entering `u`: colour it GREY (on the current path);
   * for each neighbour `v`: GREY means a back edge, so there is a **cycle** → return `[]`;
     WHITE means descend; BLACK (finished) is fine, skip it;
   * when all neighbours are done: colour `u` BLACK and append it to `post`.
3. Return `post` reversed.

The DFS keeps explicit `(vertex, next neighbour index)` frames instead of recursing, so a path of
hundreds of thousands of vertices cannot overflow the call stack.

```
edges 5→2 5→0 4→0 4→1 2→3 3→1
DFS from 0: post [0]; 1: [0,1]; 2 → 3: [0,1,3,2]; 4: [...,4]; 5: [...,5]
reversed: [5, 4, 2, 3, 1, 0]
```

## Complexity

| | |
|---|---|
| Time | O(V + E) |
| Extra space | O(V + E) (adjacency lists, colours, frame stack) |

## When to use it

Build systems, course prerequisites, spreadsheet recalculation, scheduling with dependencies;
also as pass one of Kosaraju. It produces a different (equally valid) order than Kahn's
algorithm; pick Kahn when you want "ready" vertices in a predictable FIFO order, or to process
levels.

## Usage

```rust
use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;

let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
assert_eq!(topological_sort_dfs(6, &prerequisites)?, vec![5, 4, 2, 3, 1, 0]);
assert!(topological_sort_dfs(2, &[(0, 1), (1, 0)])?.is_empty()); // cycle
```

## Common mistakes

* Returning the finishing order without reversing it, or detecting cycles with a single
  "visited" flag (it fires on edges to finished vertices). Named bug
  `topological_dfs_reverses_post_order_and_detects_unreachable_cycles`.
* Starting the DFS only from vertex 0: a cycle unreachable from it goes unnoticed (same named bug).
* Recursion on a long chain: stack overflow (named bug
  `scc_and_topological_sort_survive_a_200000_vertex_path_on_a_small_stack`).

## Related lessons

[topologicalsortkahn](../topologicalsortkahn/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md),
[dfs](../../graphtraversal/dfs/README.md), [kosaraju](../kosaraju/README.md).
