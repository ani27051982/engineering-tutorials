# Cycle detection (Rust)

`has_cycle` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphtraversal_cycledetection`.

```bash
cd dsa/rust
cargo run --example graphtraversal_cycledetection    # or: make run EXAMPLE=graphtraversal_cycledetection
```

## What it is

Does a graph contain a cycle? Directed and undirected graphs need different tests, and both have
traps in a **multigraph** (self-loops and parallel edges are allowed here):

* Directed: a cycle exists iff a DFS finds a **back edge**, an edge to a vertex that is still on
  the current DFS path.
* Undirected: every edge can be walked back, so "edge to a visited vertex" is not enough. A cycle
  exists iff DFS finds an edge to a visited vertex **other than the edge it arrived by**.

## How it works

**Directed (three colours).** WHITE = unseen, GREY = on the current path, BLACK = finished.

1. For each WHITE start vertex in ascending order, DFS (explicit stack of
   `(vertex, next neighbour index)` frames, so long paths cannot overflow the call stack).
2. Entering a vertex colours it GREY; when all its successors are done it becomes BLACK.
3. An edge to a GREY vertex closes a cycle (a self-loop is the shortest case). An edge to a
   BLACK vertex is a forward or cross edge: no cycle (diamond `0→1→3, 0→2→3`).

**Undirected (arrival edge).**

1. Give every edge an id; an undirected edge `{u, v}` appears in both lists with the same id (a
   self-loop twice in its own list).
2. DFS from every unvisited vertex, remembering the id of the edge used to enter each vertex.
3. Skip only that edge. Any other edge to a visited vertex closes a cycle: a parallel copy of the
   arrival edge (a 2-cycle in a multigraph), a self-loop, or a longer cycle. Undirected DFS has
   no cross edges, so there is nothing else to tell apart.

(Union-find over the edge list, "an edge joining two vertices already in one set", gives the same
undirected answer.)

## Complexity

| | |
|---|---|
| Time | O(V + E) |
| Extra space | O(V + E) (edge-id lists, colours, the DFS stack) |

## When to use it

Validating dependency graphs (build systems, spreadsheets, course prerequisites) before a
topological sort; deadlock detection in wait-for graphs; checking that an undirected graph is a
forest.

## Usage

```rust
use dsa::algorithms::graphtraversal::cycledetection::has_cycle;

let diamond = [(0, 1), (0, 2), (1, 3), (2, 3)];
assert!(!has_cycle(4, &diamond, true)?);           // directed: no way back
assert!(has_cycle(4, &diamond, false)?);           // undirected: 0-1-3-2-0
assert!(has_cycle(2, &[(0, 1), (0, 1)], false)?);  // parallel edges
assert!(!has_cycle(2, &[(0, 1)], false)?);         // a single edge is not a cycle
```

## Common mistakes

* Directed: a plain visited flag (two colours) reports edges to finished vertices as cycles
  (named bug `directed_cycle_check_uses_on_stack_colour_not_visited`).
* Undirected: skipping every edge back to the parent *vertex* misses parallel edges; skipping no
  edge reports every edge as a cycle (named bug
  `undirected_cycle_check_skips_only_the_arrival_edge`).
* Starting only from vertex 0: a cycle in another component, or unreachable from 0, is missed.
* Recursion on very long paths: this version keeps an explicit stack.

## Related lessons

[dfs](../dfs/README.md), [topologicalsortdfs](../../graphordering/topologicalsortdfs/README.md)
(the same three colours), [kruskal](../../minimumspanningtree/kruskal/README.md) (union-find
rejects cycle-closing edges).
