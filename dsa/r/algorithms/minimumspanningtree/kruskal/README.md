# Kruskal's algorithm (R)

File: [`kruskal.R`](kruskal.R) · functions `kruskal(n, edges)` and the helper
`core_union_find(n)`

## What it is
A minimum spanning tree (MST) connects all vertices of a weighted undirected
graph with the least total edge weight. Kruskal builds it greedily: take
edges from cheapest to most expensive and keep each one that does not close
a cycle. On a disconnected graph the result is a minimum spanning
**forest** (one tree per component).

## How it works
1. Sort the edges by weight with a STABLE sort, so equal weights keep their
   input order (R's `order()` is stable).
2. Start with every vertex in its own set (union-find).
3. For each edge u - v in sorted order: if u and v are in different sets,
   accept the edge and merge the sets; otherwise skip it (it would close a
   cycle; a self-loop always would).
4. Stop when all edges are seen; `n - components` edges were accepted.

The union-find uses union by rank and path compression, so each check is
effectively constant time. Why greedy works (cut property): the cheapest
edge crossing any cut between two current trees belongs to some MST.

## Complexity
| Time | Extra space |
|---|---|
| O(E log E) (the sort) | O(V) for the union-find |

## When to use it
Sparse graphs given as an edge list, clustering (stop early to get k
clusters), network design. For dense graphs given as adjacency, Prim is
usually faster.

## API
`kruskal(n, edges)`: list of accepted edges `c(u, v, w)` in acceptance order,
each exactly as given (orientation kept; a missing weight filled in as 1).
Negative weights and parallel edges are fine. Invalid graph → `tutorial_error`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1, 2), c(0, 3, 6), c(1, 2, 3), c(1, 3, 8), c(1, 4, 5), c(2, 4, 7), c(3, 4, 9))
kruskal(5, edges)   # (0,1,2) (1,2,3) (1,4,5) (0,3,6): total 16
```

## Common mistakes
* An unstable sort: equal-weight edges come out in another order and a
  different (equally light) tree is chosen
  (`kruskal_unstable_sort_on_ties`).
* Checking "both endpoints already seen" instead of "same set": two separate
  trees would never be joined.
* Union-find without path compression or rank: still correct, but can
  degrade to O(V) per operation.

## How to run
[`kruskal.R`](kruskal.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/minimumspanningtree/kruskal/kruskal.R
```

## Related lessons
[prim](../prim/README.md), [connectedcomponents](../../graphtraversal/connectedcomponents/README.md),
datastructures/disjointset (the full union-find lesson).
