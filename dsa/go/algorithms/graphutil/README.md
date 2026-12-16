# graphutil (support code, not a lesson)

Package `tutorials/dsa/algorithms/graphutil`, file `graphutil.go`.

Every graph algorithm in `algorithms/` takes plain inputs instead of a Graph
object, exactly like the shared fixtures:

* `n`: vertices are `0..n-1`;
* `edges`: `[][]int`, each `[u, v]` (weight 1) or `[u, v, w]`;
* `directed`: whether `[u, v]` is one-way;
* a `source` vertex where it matters.

This package turns those inputs into adjacency lists so each lesson can focus
on its algorithm.

## API

```go
type Edge struct{ To, Weight int }
const DefaultWeight = 1

func BuildAdjacency(n int, edges [][]int, directed bool) ([][]Edge, error) // O(n + E)
func CheckVertex(n, v int) error                                           // O(1)

var ErrInvalidSize, ErrVertexOutOfRange, ErrMalformedEdge
```

## Invariants the lessons rely on

* `adj[u]` keeps edges in input order, so traversals are deterministic.
* An undirected edge is appended to both endpoints' lists at the moment it is
  read, not afterwards.
* Parallel edges and self-loops are kept as given.

## Usage

```go
adj, err := graphutil.BuildAdjacency(3, [][]int{{0, 1}, {1, 2, 5}}, false)
// adj[1] == []graphutil.Edge{{To: 0, Weight: 1}, {To: 2, Weight: 5}}
```

The graph *data structure* lesson (adjacency list vs adjacency matrix) is a
separate topic: `datastructures/graph`.
