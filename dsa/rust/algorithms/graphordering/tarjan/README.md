# Tarjan's strongly connected components (Rust)

`tarjan` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphordering_tarjan`.

```bash
cd dsa/rust
cargo run --example graphordering_tarjan    # or: make run EXAMPLE=graphordering_tarjan
```

## What it is

Tarjan finds every strongly connected component (SCC) of a directed graph in **one** DFS,
without building the reversed graph. Each vertex gets a discovery `index` and a `low` link: the
smallest index reachable from its DFS subtree through at most one edge back to a vertex that is
still on Tarjan's stack. A vertex whose `low` equals its own `index` is the root of an SCC.

## How it works

1. For each unvisited vertex (ascending), start a DFS. On entering `u`: `index[u] = low[u] =
   counter++`, push `u` on the stack, mark it on-stack.
2. For each edge `u → v`:
   * `v` unvisited: descend; after it returns, `low[u] = min(low[u], low[v])`;
   * `v` visited and **on the stack**: `low[u] = min(low[u], index[v])`;
   * `v` visited and already popped into a finished SCC: ignore it.
3. When `u` finishes with `low[u] == index[u]`, pop the stack down to and including `u`: those
   vertices are one SCC.
4. Normalise: sort each component, order components by their smallest vertex.

The DFS runs on explicit `(vertex, next neighbour)` frames, so long paths cannot overflow the
call stack.

```
edges 4→2 2→4 1→3 3→1 0→4
DFS 0 (index 0) → 4 (1) → 2 (2); 2→4 on stack: low[2] = 1; 4 finishes with low 1 = index → pop {2, 4}
0 finishes: {0}; then 1 → 3: {1, 3}            result [[0], [1, 3], [2, 4]]
```

## Complexity

| | |
|---|---|
| Time | O(V + E) (+ O(V log V) to normalise) |
| Extra space | O(V) beyond the adjacency lists |

## When to use it

The same jobs as Kosaraju (condensation, 2-SAT, dependency cycles), when one pass and no
transposed graph matter. The low-link idea also finds bridges and articulation points.

## Usage

```rust
use dsa::algorithms::graphordering::tarjan::tarjan;

let edges = [(4, 2), (2, 4), (1, 3), (3, 1), (0, 4)];
assert_eq!(tarjan(5, &edges)?, vec![vec![0], vec![1, 3], vec![2, 4]]);
```

## Common mistakes

* Updating `low` from a visited vertex that is no longer on the stack: two SCCs joined one way get
  glued together (named bug `tarjan_low_link_ignores_vertices_off_the_stack`).
* Using `low[v]` instead of `index[v]` for an on-stack neighbour: still correct for SCCs, but not
  for the bridge/articulation variants, so the lesson uses `index[v]`.
* Recursion on deep graphs (named bug
  `scc_and_topological_sort_survive_a_200000_vertex_path_on_a_small_stack`).

## Related lessons

[kosaraju](../kosaraju/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md).
