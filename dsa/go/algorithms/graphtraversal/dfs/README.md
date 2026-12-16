# Depth-first search (Go)

Package `tutorials/dsa/algorithms/graphtraversal/dfs`, file `dfs.go`.

## What it is

Go as deep as possible along one path before backtracking. This version is
the recursive **pre-order**: a vertex is recorded when it is first entered,
and neighbours are tried in adjacency-list (edge input) order. The graph is
given as plain inputs (`n`, `edges`, `directed`, `source`); see
`algorithms/graphutil`.

## How it works

1. Build adjacency lists; validate `source`.
2. `visit(u)`: mark `u` seen, append it to the order, then for each
   neighbour `v` in list order that is not seen, call `visit(v)`.
3. Call `visit(source)` and return the order.

## Complexity

O(V + E) time, O(V + E) space. The recursion depth can reach V on a long
path; Go grows goroutine stacks on demand, so a 100,000-vertex path is fine
(a unit test checks it).

## When to use it

* Reachability, cycle detection, connected components, topological order
  (DFS version), strongly connected components.
* Backtracking searches (mazes, puzzles) are DFS on an implicit graph.
* Not for fewest hops: use BFS.

## API

```go
func DFS(n int, edges [][]int, directed bool, source int) ([]int, error)
// errors: graphutil.ErrInvalidSize, ErrVertexOutOfRange, ErrMalformedEdge
```

## Usage

```go
order, _ := dfs.DFS(4, [][]int{{0, 1}, {0, 2}, {1, 3}}, true, 0) // [0 1 3 2]
```

## Common mistakes

* **Marking seen after the recursive calls**: cycles recurse forever.
* **An iterative version that pushes neighbours in list order**: the stack
  pops them in reverse, giving a different order than the recursion (and the
  fixtures). Push them in reverse to match.
* **Recording post-order** when the task asks for pre-order.
