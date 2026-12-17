# Disjoint set / union-find (Go)

Package `tutorials/dsa/datastructures/disjointset`, file `disjoint_set.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/disjointset/demo
```

## What it is

A structure that keeps the elements `0..n-1` partitioned into disjoint
sets and answers two questions fast: **which set is x in** (`Find`), and
**merge the sets of a and b** (`Union`). Each set is a tree; its root is the
set's representative, and `parent[x]` points towards the root.

```
parent: [0, 0, 0, 3, 3, 5]       sets: {0, 1, 2}  {3, 4}  {5}

    0       3     5
   / \      |
  1   2     4
```

## How it works

* **Find(x)**: follow `parent` until a node is its own parent; that is the
  root. Then **path compression**: point every node on the walked path
  directly at the root, so the next Find is one step.
* **Union(a, b)**: find both roots; if they are equal, return false. Else
  **union by rank**: hang the root with the smaller rank under the other.
  On a tie, the FIRST argument's root stays the root and its rank grows by
  one; this is the only time a rank changes. (The tie rule matters: the
  fixtures compare which root `Find` returns.)
* `SizeOf` reads a per-root size counter maintained by `Union`; `Count` is
  the number of roots; `Groups` scans `x = 0..n-1`, which yields every set in
  ascending order, the sets ordered by their smallest element.

Rank is an upper bound on a tree's height. Union by rank alone keeps heights
O(log n); with path compression the amortised cost per operation becomes
O(α(n)), where α (the inverse Ackermann function) is at most 4 for any
input that fits in the universe.

## Complexity

| Operation | Time |
|---|---|
| `New` | O(n) |
| `Find`, `Union`, `Connected`, `SizeOf` | O(α(n)) amortised |
| `Count` | O(1) |
| `Groups` | O(n α(n)) |

## When to use it

* Connectivity under edge additions: "are these two computers connected
  yet?", counting islands, connected components of an edge stream.
* Kruskal's minimum spanning tree (skip an edge whose endpoints are already
  connected), cycle detection in undirected graphs, percolation, image
  segmentation, equivalence of variables in type inference.
* Not when edges are also deleted (union-find cannot split sets) or when you
  need the actual path between two elements (use BFS/DFS).

## API

```go
var ErrNegativeSize, ErrElementOutOfRange
func New(n int) (*DisjointSet, error)
(d) Find(x int) (int, error)
(d) Union(a, b int) (bool, error)    // true if two sets merged
(d) Connected(a, b int) (bool, error)
(d) Count() int                      // number of sets
(d) SizeOf(x int) (int, error)
(d) Groups() [][]int                 // ascending, ordered by smallest element
```

## Usage

```go
d, _ := disjointset.New(6)
d.Union(0, 1)
d.Union(1, 2)
d.Union(4, 5)
ok, _ := d.Connected(0, 2)
fmt.Println(ok, d.Count(), d.Groups()) // true 3 [[0 1 2] [3] [4 5]]
```

## Common mistakes

* **Linking the elements instead of their roots** (`parent[a] = b`): this
  splits trees and loses members.
* **Growing the rank on every union** instead of only on ties: ranks no
  longer bound heights, and the tie rule picks a different root.
* **Decrementing the set count** when the two elements were already
  together.
* **Recursive path compression on huge inputs**: deep recursion before the
  first compression; the two-pass loop used here has no recursion.
* **Reading `setSize[x]` for a non-root x**: sizes are only maintained at
  roots.

## Related lessons

* `algorithms/minimumspanningtree/kruskal`: the classic user of union-find.
* `algorithms/graphtraversal/connectedcomponents`: the BFS/DFS way to find
  the same groups on a fixed graph.
* `datastructures/graph`: the graph whose components these sets track.
