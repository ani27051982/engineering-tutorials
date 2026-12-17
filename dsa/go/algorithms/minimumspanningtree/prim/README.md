# Prim's minimum spanning tree (Go)

Package `tutorials/dsa/algorithms/minimumspanningtree/prim`, file `prim.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/minimumspanningtree/prim/demo
```

## What it is

Another way to build a **minimum spanning tree** (the cheapest set of edges
connecting every vertex of a weighted undirected graph). Where Kruskal picks
the cheapest edge anywhere, Prim grows **one tree** from a start vertex,
always adding the cheapest edge that leaves it. For a disconnected graph this
version restarts in each component and returns a minimum spanning forest.

## How it works (lazy Prim)

1. Validate and build undirected adjacency lists.
2. For `root = 0, 1, ..., n-1` not yet in the forest:
   * put `root` in the tree and push all its edges to outside vertices on a
     binary min-heap (ordered by weight, then push order);
   * pop the cheapest edge `(u, v, w)`. If `v` is already in the tree, the
     entry is **stale** (v joined through a cheaper edge after this one was
     pushed): skip it;
   * otherwise record `[u, v, w]` (u is the tree side), add `v`, push `v`'s
     edges to outside vertices; repeat until the heap is empty.
3. Return the recorded edges.

"Lazy" means stale entries stay in the heap instead of having their keys
decreased; `container/heap` has no decrease-key, and the extra entries only
cost a log factor.

**Why it is correct (cut property).** The cheapest edge between the current
tree and the rest of the graph belongs to some minimum spanning tree.

## Complexity

| | Cost |
|---|---|
| Time | O(E log E) with a binary heap (O(V^2) with an array, good for dense graphs) |
| Space | O(V + E) |

When several minimum trees exist, which one you get depends on heap
tie-breaks; the total weight and the number of edges never do.

## When to use it

* Same problems as Kruskal: cheapest network connecting all sites.
* Graphs given as adjacency lists, or dense graphs (array version).
* When you want the tree to grow from a particular vertex.

## API

```go
func Prim(n int, edges [][]int) ([][]int, error) // [u, v, w], u already in the tree
```

Errors: the shared `graphutil` validation.

## Usage

```go
pipes := [][]int{{0, 1, 4}, {1, 2, 2}, {0, 2, 5}, {2, 3, 1}, {1, 3, 3}}
prim.Prim(4, pipes) // [[0 1 4] [1 2 2] [2 3 1]], total 7
```

## Common mistakes

* **No stale-entry check**: a vertex reached by two heap entries is added
  twice, giving too many edges and a cycle.
* **Only growing from vertex 0**: on a disconnected graph the other
  components are silently missing.
* **Mixing it up with Dijkstra**: Dijkstra orders by distance from the
  source (`dist[u] + w`), Prim by the single edge weight `w`.

## Related lessons

[Kruskal](../kruskal/README.md), [Dijkstra](../../shortestpath/dijkstra/README.md)
(same heap pattern).
