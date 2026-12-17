# Kruskal's minimum spanning tree (Go)

Package `tutorials/dsa/algorithms/minimumspanningtree/kruskal`, file
`kruskal.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/minimumspanningtree/kruskal/demo
```

## What it is

A **minimum spanning tree** (MST) of a connected, weighted, undirected graph
is a set of edges that connects every vertex with the smallest total weight
(it has `n - 1` edges and no cycle). For a disconnected graph you get a
**minimum spanning forest**: one tree per component. Kruskal builds it by
taking the cheapest edges first and skipping any edge that would close a
cycle.

## How it works

1. Validate; fill in weight 1 for `[u, v]` edges.
2. **Stable** sort of the edges by weight (ties keep input order, so the
   answer is deterministic).
3. Start with every vertex in its own set (a union-find / disjoint set).
4. For each edge in sorted order: if `find(u) != find(v)`, accept it and
   `union` the two sets; otherwise it would close a cycle, skip it. A
   self-loop always has `find(u) == find(v)`.
5. Return the accepted edges in acceptance order, each exactly as given.

**Why it is correct (cut property).** For any split of the vertices into two
groups, the cheapest edge crossing the split belongs to some MST. When
Kruskal accepts an edge, every cheaper edge has already been considered, so it
is the cheapest edge leaving its endpoint's current tree.

**Union-find** keeps a parent pointer per vertex; the root names the set.
Union by rank (hang the shorter tree under the taller) and path halving in
`find` make each operation almost O(1).

## Complexity

| | Cost |
|---|---|
| Time | O(E log E) (the sort dominates; union-find is O(E α(V))) |
| Space | O(V + E) |

## When to use it

* Network design: the cheapest cables, pipes or roads connecting all sites.
* Sparse graphs given as an edge list; clustering (stop before the last
  `k - 1` edges to get `k` clusters).
* On dense graphs with an adjacency matrix, Prim's O(V^2) version can win.

## API

```go
func Kruskal(n int, edges [][]int) ([][]int, error) // [u, v, w] in acceptance order
```

Errors: the shared `graphutil` validation.

## Usage

```go
cables := [][]int{{0, 1, 4}, {1, 2, 2}, {0, 2, 5}, {2, 3, 1}, {1, 3, 3}}
tree, _ := kruskal.Kruskal(4, cables) // [[2 3 1] [1 2 2] [0 1 4]], total 7
```

## Common mistakes

* **Unstable sort on ties**: still a minimum tree, but possibly a different
  edge set than expected, so results are not reproducible.
* **Cycle test by "both endpoints already seen"**: two separate trees can
  both contain seen vertices; only union-find (or a search) answers "same
  tree?".
* **Accepting a self-loop** (especially a cheap negative one).
* **Stopping when `n - 1` edges are found** on a disconnected graph: it never
  happens; just scan all edges.

## Related lessons

[Prim](../prim/README.md), [connected components](../../graphtraversal/connectedcomponents/README.md),
[cycle detection](../../graphtraversal/cycledetection/README.md).
