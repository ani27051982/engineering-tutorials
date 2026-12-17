# Depth-first search (Rust)

`dfs` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphtraversal_dfs`.

```bash
cd dsa/rust
cargo run --example graphtraversal_dfs    # or: make run EXAMPLE=graphtraversal_dfs
```

## What it is

Explores a graph by going as deep as possible along one path before backing up to try the next
branch, like walking a maze with one hand on the wall. The output here is the **pre-order**: the
order in which vertices are first visited.

## How it works

1. Build adjacency lists from `n` and `edges` (`graphutil::adjacency`), keeping input order.
2. `visit(u)`: mark `u` as seen, append it to the output, then for each neighbour `v` in
   adjacency order, if `v` is still unseen, `visit(v)`.
3. Call `visit(source)` and return the output (only reachable vertices).

The "still unseen" check happens inside the loop, because an earlier neighbour's subtree may have
reached `v` already.

## Complexity

| | |
|---|---|
| Time | O(V + E) |
| Extra space | O(V) for the seen marks and the recursion (as deep as the longest DFS path) |

## When to use it

Reachability, cycle detection, connected components, topological sort (by finishing time), maze
solving, backtracking searches, finding bridges and strongly connected components.

## Usage

```rust
use dsa::algorithms::graphtraversal::dfs::dfs;

let edges = [(0, 1), (0, 2), (1, 3), (1, 4), (2, 5)];
assert_eq!(dfs(6, &edges, false, 0)?, vec![0, 1, 3, 4, 2, 5]);
```

## Common mistakes

* Forgetting the seen marks: infinite recursion on any cycle.
* An iterative version that pushes neighbours in order: it visits them in **reverse**. Push them
  reversed (or use an index per frame) to match the recursive order.
* Deep recursion on huge path-like graphs; switch to an explicit stack there.
