# Topological sort, Kahn's algorithm (Rust)

`topological_sort_kahn` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graphordering_topologicalsortkahn`.

```bash
cd dsa/rust
cargo run --example graphordering_topologicalsortkahn    # or: make run EXAMPLE=graphordering_topologicalsortkahn
```

## What it is

A topological order of a directed graph lists every vertex so that each edge `u → v` has `u`
before `v`: an order in which to take courses so every prerequisite comes first. It exists exactly
when the graph has no directed cycle (a DAG).

## How it works

1. Build directed adjacency lists and count each vertex's **in-degree** (incoming edges).
2. Enqueue every vertex with in-degree 0 **in ascending id order** on the tutorial `Queue`.
3. Dequeue `u`, output it, and "remove" its edges: decrement the in-degree of each successor `v`
   (in input order); when it reaches 0, enqueue `v`.
4. If every vertex was output, that is the order. Otherwise the remaining vertices sit on or behind
   a cycle, and the function returns an empty `Vec`.

The ascending seed and the FIFO queue make the result deterministic, so all six languages agree.

## Complexity

| | |
|---|---|
| Time | O(V + E) |
| Extra space | O(V) for in-degrees and the queue (plus the adjacency lists) |

## When to use it

Build systems and package managers (compile dependencies first), course scheduling, spreadsheet
recalculation, task pipelines, detecting whether a dependency graph has a cycle.

## Usage

```rust
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;

let prerequisites = [(5, 2), (5, 0), (4, 0), (4, 1), (2, 3), (3, 1)];
assert_eq!(topological_sort_kahn(6, &prerequisites)?, vec![4, 5, 2, 0, 3, 1]);
assert_eq!(topological_sort_kahn(2, &[(0, 1), (1, 0)])?, vec![]); // cycle
```

The graph is always treated as directed; an out-of-range endpoint is
`Err(DsaError::VertexOutOfRange)`.

## Common mistakes

* Returning the partial order when there is a cycle instead of reporting it.
* Seeding the queue in an arbitrary order (a hash set), which makes the output nondeterministic.
* Using a stack or priority queue: still a valid topological order, but a different one from the
  fixtures.
* Applying it to an undirected graph, where every edge is a 2-cycle.
