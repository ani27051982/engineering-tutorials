# Graph: adjacency list and adjacency matrix (Go)

Package `tutorials/dsa/datastructures/graph`: `graph.go` (the `Graph`
interface, errors, shared helpers), `adjacency_list.go`,
`adjacency_matrix.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/graph/demo
```

## What it is

A graph is a set of vertices joined by edges. This lesson stores a
**simple, unweighted** graph on vertices `0..n-1` (fixed at construction),
directed or undirected, in the two classic representations behind ONE
interface:

```
edges 0-1, 0-3, 1-2 (undirected)

adjacency list           adjacency matrix
0: [1, 3]                  0 1 2 3
1: [0, 2]               0 [0 1 0 1]
2: [1]                  1 [1 0 1 0]
3: [0]                  2 [0 1 0 0]
                        3 [1 0 0 0]
```

"Simple" means no self-loops and no parallel edges (the matrix cannot
represent them, so both types refuse them). An undirected edge is stored in
both directions but counted once.

## How it works

* `AddEdge(u, v)` checks the range and `u != v`, returns false if the edge
  already exists, otherwise stores `u -> v` (and `v -> u` if undirected).
  The list appends to `adj[u]`; the matrix sets `has[u][v]`.
* `RemoveEdge` deletes both directions of an undirected edge.
* `Neighbors(u)` is ascending: the list sorts a copy, the matrix scans row u.
* `InDegree(u)`: the matrix counts column u; the list has to scan every
  neighbour list (a directed list stores outgoing edges only).
* `Edges()` walks every vertex's sorted neighbours and keeps `u < v` for
  undirected graphs, so each edge appears once, sorted lexicographically.

## Complexity

| Operation | Adjacency list | Adjacency matrix |
|---|---|---|
| construct | O(V) | O(V^2) |
| `AddEdge`, `HasEdge` | O(deg u) | O(1) |
| `RemoveEdge` | O(deg u + deg v) | O(1) |
| `Neighbors` | O(deg log deg) | O(V) |
| `Degree` | O(1) | O(V) |
| `InDegree` | O(V + E) | O(V) |
| `Edges` | O(V + E log E) | O(V^2) |
| space | O(V + E) | O(V^2) |

## When to use which

* **Adjacency list**: sparse graphs (E much smaller than V^2), which is most
  real graphs (road maps, social networks, dependency graphs); traversals in
  O(V + E).
* **Adjacency matrix**: dense graphs, many "is there an edge?" questions,
  small V, or algorithms that are naturally matrix-based (Floyd-Warshall).
* Neither when edges carry weights or parallel edges matter: the graph
  algorithms in `algorithms/` take `(n, edges)` lists with weights instead.

## API

```go
var ErrNegativeVertexCount, ErrVertexOutOfRange, ErrSelfLoop

type Graph interface {
    AddEdge(u, v int) (bool, error)    // true if new
    RemoveEdge(u, v int) (bool, error) // true if it existed
    HasEdge(u, v int) (bool, error)
    Neighbors(u int) ([]int, error)    // ascending
    Degree(u int) (int, error)         // out-degree if directed
    InDegree(u int) (int, error)
    Edges() [][2]int                   // sorted; undirected once with u < v
    VertexCount() int
    EdgeCount() int
    Directed() bool
}
func NewAdjacencyList(n int, directed bool) (*AdjacencyList, error)
func NewAdjacencyMatrix(n int, directed bool) (*AdjacencyMatrix, error)
```

## Usage

```go
g, _ := graph.NewAdjacencyList(4, false)
g.AddEdge(0, 3)
g.AddEdge(0, 1)
added, _ := g.AddEdge(3, 0)    // same undirected edge
n, _ := g.Neighbors(0)
fmt.Println(added, n, g.Edges()) // false [1 3] [[0 1] [0 3]]
```

## Common mistakes

* **Removing only one direction** of an undirected edge: `HasEdge(v, u)`
  still answers true.
* **Accepting parallel edges or self-loops** in the list, which then
  disagrees with the matrix.
* **Listing undirected edges twice** in `Edges`, or counting them twice in
  `EdgeCount`.
* **Assuming the out-degree is the in-degree** in a directed graph.
* **Mixing this sorted-neighbour graph with the algorithms' adjacency
  lists**, which keep edge insertion order (`algorithms/graphutil`).

## Related lessons

* `algorithms/graphutil`: `(n, edges)` to insertion-ordered adjacency lists,
  used by every graph algorithm.
* `algorithms/graphtraversal/bfs`, `algorithms/graphtraversal/dfs`.
* `datastructures/disjointset`: connectivity under edge additions.
