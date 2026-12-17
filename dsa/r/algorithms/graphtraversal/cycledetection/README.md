# Cycle detection (R)

File: [`has_cycle.R`](has_cycle.R) · function `has_cycle(n, edges, directed)`

## What it is
Does a graph contain a cycle? The answer decides whether a set of
dependencies can be ordered at all (directed) or whether a network is a
forest (undirected). Graphs may have self-loops and parallel edges
(multigraphs).

## How it works
**Directed: three colours.** WHITE = not visited, GREY = on the current DFS
path, BLACK = finished.
1. For every start vertex 0..n-1 that is still white, run DFS.
2. Entering u makes it grey; after all its neighbours it becomes black.
3. An edge u -> v with v GREY goes back up the current path: a cycle (a
   self-loop u -> u is the shortest one). An edge to a BLACK vertex is not a
   cycle: that vertex's subtree is finished (diamond 0->1->3, 0->2->3).

**Undirected: skip the arrival edge.** Each edge sits in both endpoints'
lists, so going straight back along the edge we arrived by must not count.
1. DFS from every unvisited vertex, remembering the INDEX of the edge used to
   reach each vertex.
2. Any other edge to an already visited vertex closes a cycle. Two parallel
   edges u-v are a cycle of length 2 and a self-loop is a cycle, which is
   why we skip the arrival *edge*, not every edge back to the parent *vertex*.

Both DFSs are iterative (explicit frames, as in [dfs](../dfs/README.md)), so
long paths do not hit R's recursion limit.

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists + edge indexes) |

## When to use it
Dependency checks (build systems, spreadsheets, course prerequisites),
deadlock detection, checking that an undirected graph is a forest before
treating it as a tree. Union-find over the edge list (a cycle iff an edge
joins two vertices already in one set) answers the undirected question too.

## API
`has_cycle(n, edges, directed)`: TRUE or FALSE. Weights are ignored.
Invalid `n`, endpoint or `directed` → `tutorial_error`.

## Usage
```r
source("load_all.R")
has_cycle(4, list(c(0, 1), c(0, 2), c(1, 3), c(2, 3)), directed = TRUE)  # FALSE (diamond)
has_cycle(3, list(c(0, 1), c(1, 2), c(2, 0)), directed = TRUE)           # TRUE
has_cycle(2, list(c(0, 1), c(0, 1)), directed = FALSE)                   # TRUE (parallel edges)
```

## Common mistakes
* Directed: a single "visited" flag reports the diamond as a cycle
  (`directed_cycle_check_uses_visited_not_on_stack`).
* Undirected: treating the edge back to the parent as a cycle (every edge
  would be one), or skipping every edge to the parent vertex (misses
  parallel edges). Track the arrival edge's index.
* Starting only from vertex 0: cycles in other components are missed
  (`cycle_check_only_from_vertex_zero`).

## How to run
[`has_cycle.R`](has_cycle.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphtraversal/cycledetection/has_cycle.R
```

## Related lessons
[dfs](../dfs/README.md), [topologicalsortdfs](../../graphordering/topologicalsortdfs/README.md)
(the same grey test), [kruskal](../../minimumspanningtree/kruskal/README.md) (union-find).
