# Prim's algorithm (R)

File: [`prim.R`](prim.R) · function `prim(n, edges)`

## What it is
Another greedy minimum spanning tree algorithm. Instead of sorting all
edges, Prim grows one tree from a start vertex, always adding the cheapest
edge that leaves the tree. When a component is finished it restarts from the
smallest vertex not yet covered, so a disconnected graph gives a minimum
spanning **forest**, like Kruskal.

## How it works (lazy version)
1. For each root 0, 1, ..., n-1 not yet in the forest: mark it, push all its
   edges `(w, u, v)` on a min-heap (GraphMinHeap).
2. Pop the cheapest edge. If its far end v is already in the tree, the entry
   is **stale** (v joined through a cheaper edge since): skip it.
3. Otherwise add v and the edge `c(u, v, w)`, and push v's edges to vertices
   outside the tree.
4. When the heap is empty the component is spanned: go to the next root.

"Lazy" means keys are never decreased: duplicates are pushed and skipped
when stale, so the heap can hold up to E entries. Why it works (cut
property): the cheapest edge leaving the tree crosses the cut (tree, rest).

## Complexity
| Time | Extra space |
|---|---|
| O(E log E) | O(V + E) |

(An "eager" version with a decrease-key heap is O(E log V); with an array
instead of a heap, O(V²), the best choice for dense graphs.)

## When to use it
Dense graphs, graphs given as adjacency lists or matrices, or when you want
the tree to grow from a particular vertex.

## API
`prim(n, edges)`: list of chosen edges `c(u, v, w)` with u already in the
tree. When several MSTs exist, which one Prim returns depends on heap
tie-breaks; the total weight and edge count always equal Kruskal's.
Invalid graph → `tutorial_error`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1, 2), c(0, 3, 6), c(1, 2, 3), c(1, 3, 8), c(1, 4, 5), c(2, 4, 7), c(3, 4, 9))
chosen <- prim(5, edges)
sum(sapply(chosen, `[`, 3))   # 16, the same total as kruskal(5, edges)
```

## Common mistakes
* No stale-entry check: a vertex is added twice and the "tree" gets a cycle
  (`prim_without_stale_entry_check_adds_vertex_twice`).
* Growing only from vertex 0 on a disconnected graph
  (`prim_only_spans_component_of_vertex_zero`).
* Taking a self-loop because its weight is very negative.

## How to run
[`prim.R`](prim.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/minimumspanningtree/prim/prim.R
```

## Related lessons
[kruskal](../kruskal/README.md), [dijkstra](../../shortestpath/dijkstra/README.md)
(the same heap loop, ordered by path length instead of edge weight).
