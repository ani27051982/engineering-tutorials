# Connected components (Go)

Package `tutorials/dsa/algorithms/graphtraversal/connectedcomponents`, file
`connected_components.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphtraversal/connectedcomponents/demo
```

## What it is

Splits an **undirected** graph into groups of vertices that can reach each
other: friend circles, islands of a network, pieces of an image. Every vertex
belongs to exactly one component; an isolated vertex is a component on its
own. Edges are always treated as undirected (for directed graphs see strongly
connected components).

## How it works

1. Build undirected adjacency lists (`graphutil.BuildAdjacency`).
2. For `s = 0, 1, ..., n-1`: if `s` is not seen, start a BFS from it. Mark a
   vertex seen when it is **enqueued**. Every vertex the BFS dequeues belongs
   to `s`'s component.
3. Normalise with `graphutil/groups`: each component sorted, components
   ordered by their smallest vertex. Any traversal order (BFS, DFS,
   union-find) gives this same answer.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E), plus O(V log V) to normalise |
| Space | O(V + E) |

## When to use it

* "Which vertices are connected?" on a static graph.
* Counting islands, clustering after thresholding edges.
* If edges arrive over time and you only ask "are u and v connected?", a
  disjoint set (union-find) answers in near O(1) per operation.

## API

```go
func ConnectedComponents(n int, edges [][]int) ([][]int, error) // normalised, never nil
```

Errors: the shared `graphutil` validation.

## Usage

```go
circles, _ := connectedcomponents.ConnectedComponents(6, [][]int{{0, 1}, {1, 2}, {3, 4}})
// [[0 1 2] [3 4] [5]]
```

## Common mistakes

* **Forgetting isolated vertices**: iterate over all vertices, not over the
  endpoints of edges.
* **Marking seen on dequeue**: a vertex can be queued several times (wasted
  work, duplicates in the component).
* **Using it on a directed graph** and calling the result "strongly
  connected": that needs Kosaraju or Tarjan.

## Related lessons

[BFS](../bfs/README.md), [bipartite check](../bipartitecheck/README.md),
[Kosaraju](../../graphordering/kosaraju/README.md) and [Tarjan](../../graphordering/tarjan/README.md)
(directed version), [Kruskal](../../minimumspanningtree/kruskal/README.md) (union-find).
