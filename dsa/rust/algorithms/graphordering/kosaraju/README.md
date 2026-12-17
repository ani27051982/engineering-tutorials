# Kosaraju's strongly connected components (Rust)

`kosaraju` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphordering_kosaraju`.

```bash
cd dsa/rust
cargo run --example graphordering_kosaraju    # or: make run EXAMPLE=graphordering_kosaraju
```

## What it is

In a directed graph, a strongly connected component (SCC) is a maximal set of vertices that can
all reach each other. Collapsing each SCC to one vertex leaves a DAG (the *condensation*).
Kosaraju finds the SCCs with two depth-first searches: one on the graph, one on its transpose.

## How it works

1. **Pass 1** — DFS over vertices `0..n` on the graph; append each vertex to `order` when it
   finishes.
2. **Transpose** — reverse every edge.
3. **Pass 2** — walk `order` from the end (latest finish first). Each vertex not yet assigned
   starts a DFS on the reversed graph; every unassigned vertex it reaches is one SCC.
4. Normalise: sort each component, then order components by their smallest vertex.

Why it works: the vertex that finishes last lies in a *source* SCC of the condensation. In the
reversed graph that SCC is a sink, so the second DFS from it cannot escape into another SCC.
Each later start, in decreasing finishing time, is again in a source SCC of what remains.

Both passes use explicit stacks, so deep graphs do not overflow the call stack.

```
edges 0→1 1→2 2→0 2→3 3→4 4→5 5→3 6→5 6→7 7→6
SCCs: {0,1,2}, {3,4,5}, {6,7}
```

## Complexity

| | |
|---|---|
| Time | O(V + E) (+ O(V log V) to normalise) |
| Extra space | O(V + E) (the transposed graph, order, stacks) |

## When to use it

Finding mutually dependent modules, 2-SAT, simplifying a graph to its condensation DAG before a
topological sort. It is the easiest SCC algorithm to get right; Tarjan does it in one pass and
without building the transpose.

## Usage

```rust
use dsa::algorithms::graphordering::kosaraju::kosaraju;

let edges = [(0, 1), (1, 2), (2, 0), (2, 3), (3, 4), (4, 5), (5, 3), (6, 5), (6, 7), (7, 6)];
assert_eq!(kosaraju(8, &edges)?, vec![vec![0, 1, 2], vec![3, 4, 5], vec![6, 7]]);
```

## Common mistakes

* Running pass 2 on the *original* graph: components merge.
* Using discovery order instead of finishing order in pass 2.
* Recursive DFS on long paths: stack overflow (named bug
  `scc_and_topological_sort_survive_a_200000_vertex_path_on_a_small_stack`).

## Related lessons

[tarjan](../tarjan/README.md) (one pass, same result),
[topologicalsortdfs](../topologicalsortdfs/README.md) (pass 1 is the same DFS),
[connectedcomponents](../../graphtraversal/connectedcomponents/README.md) (undirected version).
