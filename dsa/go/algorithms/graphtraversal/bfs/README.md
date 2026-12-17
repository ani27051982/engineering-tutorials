# Breadth-first search (Go)

Package `tutorials/dsa/algorithms/graphtraversal/bfs`, file `bfs.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphtraversal/bfs/demo
```

## What it is

Visit a graph level by level: the source, then everything one edge away,
then everything two edges away, and so on. The graph is given as plain
inputs (`n`, `edges`, `directed`, `source`); `algorithms/graphutil` turns
them into adjacency lists that keep edge order, so the visit order is
deterministic and matches the shared fixtures.

## How it works

1. Build adjacency lists; validate `source`.
2. Mark `source` as seen and enqueue it on the tutorial circular-buffer queue
   (`datastructures/queue`).
3. While the queue is not empty: dequeue `u`, append it to the order, and for
   each neighbour `v` of `u` in list order that is not seen, mark it seen
   **and then** enqueue it.
4. Return the order. Unreachable vertices never appear.

## Complexity

V = vertices, E = edges. O(V + E) time, O(V + E) space (adjacency lists,
`seen`, queue).

## When to use it

* Fewest hops in an unweighted graph (shortest path by edge count).
* Level-by-level processing: social-network degrees, web crawling by depth,
  spreading processes.
* Reachability (DFS works too).
* Weighted shortest paths need Dijkstra instead.

## API

```go
func BFS(n int, edges [][]int, directed bool, source int) ([]int, error)
// errors: graphutil.ErrInvalidSize, ErrVertexOutOfRange, ErrMalformedEdge
```

## Usage

```go
order, _ := bfs.BFS(5, [][]int{{0, 1}, {0, 2}, {1, 3}}, false, 0) // [0 1 2 3]
```

## Common mistakes

* **Marking vertices as seen when dequeued** instead of when enqueued: the
  same vertex can enter the queue many times.
* **Using a stack**: that is (iterative) DFS, not BFS.
* **Adding an undirected edge to one list only.**
* **Forgetting unreachable parts**: BFS from one source only finds its own
  component (see `connectedcomponents`).
