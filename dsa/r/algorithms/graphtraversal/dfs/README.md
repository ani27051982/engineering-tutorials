# Depth-first search (R)

File: [`dfs.R`](dfs.R) · function `dfs(n, edges, directed, source)`

## What it is
Explore a graph by going as deep as possible along one branch before
backtracking. The output is the **pre-order**: a vertex is listed when it
is first reached.

## How it works
The textbook version is recursive:
`visit(u): mark u; output u; for v in adj[u]: if v unseen: visit(v)`.
R allows only a few thousand nested calls, so this lesson keeps the call
stack explicitly in the tutorial `Stack`:
1. Push the frame (source, next neighbour index 1); mark and output the source.
2. Pop a frame (u, i). If u has no i-th neighbour, u is finished ("return").
3. Otherwise push (u, i + 1) so we come back to u later, then look at the
   i-th neighbour v; if unseen, mark it, output it and push (v, 1) ("call").
4. Repeat until the stack is empty.
This gives exactly the recursive order.

## Complexity
O(V + E) time, O(V) extra space.

## When to use it
Reachability, connected components, cycle detection, topological order
(DFS finishing times), maze solving, the building block of many graph algorithms.

## API
`dfs(n, edges, directed, source)`: integer vector of the reachable vertices
in pre-order; inputs as for `bfs`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))
dfs(6, edges, directed = FALSE, source = 0)   # 0 1 3 4 2 5
```

## Common mistakes
* Recursive DFS in R on a long path: "evaluation nested too deeply"
  (guarded by a named regression test on a 10,000-vertex path).
* Iterative DFS that pushes all neighbours at once in adjacency order: it
  visits them in reverse. Push them in reverse to get the recursive order.
* Forgetting the `seen` check, which loops forever on a cycle.

## How to run
[`dfs.R`](dfs.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphtraversal/dfs/dfs.R
```
