# Graph: adjacency list and adjacency matrix (Rust)

| Representation | File | Type |
|---|---|---|
| Adjacency list | [`adjacencylist.rs`](adjacencylist.rs) | `AdjacencyListGraph` |
| Adjacency matrix | [`adjacencymatrix.rs`](adjacencymatrix.rs) | `AdjacencyMatrixGraph` |

Both implement the `Graph` trait in [`mod.rs`](mod.rs), so code written against the trait works with
either one.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `graph`.

```bash
cd dsa/rust
cargo run --example graph    # or: make run EXAMPLE=graph
```

## What it is

A graph is a set of vertices joined by edges: road networks, social networks, dependencies between
tasks, web links. This lesson stores a **simple, unweighted** graph on vertices `0..n` (no
self-loops, no parallel edges), either **directed** (`u → v` is one-way) or **undirected** (an edge
joins both ways and counts once). The algorithms that run on graphs (BFS, DFS, shortest paths,
spanning trees) are separate lessons under `algorithms/`.

## How it works

Adjacency list:

1. Keep one `Vec<usize>` of neighbours per vertex.
2. `add_edge(u, v)`: check both vertices exist and `u != v`; if `v` is already in `u`'s list,
   return `false`; otherwise push `v` (and push `u` onto `v`'s list when undirected).
3. `remove_edge(u, v)`: remove `v` from `u`'s list, and `u` from `v`'s list when undirected.
4. `has_edge(u, v)` scans `u`'s list.

Adjacency matrix:

1. Keep an `n × n` table of booleans, one flat `Vec<bool>` with cell `(u, v)` at `u * n + v`.
2. Adding or removing an edge sets one cell (two, symmetric, when undirected).
3. `neighbors(u)` scans row `u`, so it comes out sorted.

Both answer in **sorted** order (`neighbors` ascending, `edges` lexicographic, an undirected edge
listed once with `u < v`) so the two always agree exactly. Errors change nothing:
`GraphError::VertexOutOfRange` for a vertex `>= n`, `GraphError::SelfLoop` for `add_edge(u, u)`.

## Complexity

| Operation | List | Matrix |
|---|---|---|
| `add_edge`, `remove_edge`, `has_edge` | O(deg) | O(1) |
| `neighbors` (sorted), `degree` | O(deg log deg) | O(V) |
| `in_degree` | O(V + E) | O(V) |
| `edges` | O(V + E) plus sorting | O(V²) |
| `vertex_count`, `edge_count` | O(1) | O(1) |
| space | O(V + E) | O(V²) |

## When to use which

Sparse graphs (E much smaller than V², like road maps or social networks) want a **list**: memory
grows with the edges, and traversals touch each edge once. Small or dense graphs, or algorithms
that ask "is there an edge u–v?" inside a loop (Floyd–Warshall, transitive closure), want a
**matrix**. Weighted graphs store `(neighbour, weight)` pairs or a matrix of weights; the
algorithms in this repository use `algorithms::graphutil` for that.

## API

| Fixture name | Rust (trait `Graph`) | Returns |
|---|---|---|
| `new(n, directed)` | `AdjacencyListGraph::new(n, directed)` / `AdjacencyMatrixGraph::new(n, directed)` | |
| `add_edge(u, v)` / `remove_edge(u, v)` | same | `Result<bool, GraphError>`: whether it changed |
| `has_edge(u, v)` | same | `Result<bool, GraphError>` |
| `neighbors(u)` | same | `Result<Vec<usize>, GraphError>`, ascending |
| `degree(u)` / `in_degree(u)` | same | `Result<usize, GraphError>` |
| `edges()` | same | sorted `Vec<(usize, usize)>` |
| `vertex_count()`, `edge_count()`, `is_directed()` | same | |

Negative vertices in the fixtures are impossible with `usize`; the replay harness reports them as
errors.

## Usage

```rust
use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
use dsa::datastructures::graph::{Graph, GraphError};

let mut g = AdjacencyListGraph::new(4, false);
g.add_edge(0, 1)?;
g.add_edge(2, 0)?;
assert_eq!(g.add_edge(1, 0), Ok(false)); // undirected: already there
assert_eq!(g.neighbors(0), Ok(vec![1, 2]));
assert_eq!(g.edges(), vec![(0, 1), (0, 2)]);
assert_eq!(g.add_edge(3, 3), Err(GraphError::SelfLoop { vertex: 3 }));
```

## Common mistakes

* Removing only one direction of an undirected edge (`undirected_remove_edge_removes_both_directions`).
* Accepting parallel edges or self-loops, which inflates degrees and edge counts
  (`graph_rejects_parallel_edges_and_self_loops`).
* Listing (and counting) each undirected edge twice (`undirected_edges_listed_once`).
* Allocating a V² matrix for a large sparse graph.
* Assuming neighbour order: an adjacency list keeps insertion order unless you sort.

## Related lessons

[BFS](../../algorithms/graphtraversal/bfs/README.md), [DFS](../../algorithms/graphtraversal/dfs/README.md),
[Dijkstra](../../algorithms/shortestpath/dijkstra/README.md),
[Kruskal](../../algorithms/minimumspanningtree/kruskal/README.md),
[disjoint set](../disjointset/README.md), [matrix](../matrix/README.md),
[linked list](../linkedlist/README.md) (the classic way to store each adjacency list).
