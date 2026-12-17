# Breadth-first search (R)

File: [`bfs.R`](bfs.R) · function `bfs(n, edges, directed, source)`

## What it is
Visit the vertices of a graph in order of their distance (number of edges)
from a source: first the source, then all its neighbours, then theirs, and
so on.

## How it works
1. Build adjacency lists from the plain inputs with `graphutil_adjacency()`
   (insertion order kept; an undirected edge goes into both lists).
2. Mark the source seen and put it in a FIFO queue (the tutorial `Queue`
   from `datastructures/queue`).
3. Repeatedly dequeue a vertex `u`, output it, and enqueue every neighbour
   not yet seen, marking it seen **when it is enqueued**.
4. Stop when the queue is empty. Unreachable vertices are never output.

## Complexity
O(V + E) time, O(V) extra space.

## When to use it
Fewest hops / unweighted shortest paths, level-by-level processing,
checking reachability, finding the connected component of a vertex.

## API
`bfs(n, edges, directed, source)`: integer vector of the reachable vertices
in visit order. `n`: vertices `0..n-1`; `edges`: list of `c(u, v)` or
`c(u, v, w)` (weights ignored); bad vertex → `tutorial_index_error`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))
bfs(6, edges, directed = FALSE, source = 0)   # 0 1 2 3 4 5
```

## Common mistakes
* Marking a vertex seen when it is dequeued instead of enqueued: the same
  vertex can then be queued many times.
* Using a stack instead of a queue (that is a DFS-like order).
* Growing the result with `c(order, u)` in a loop: O(V²) in R. Preallocate.

## How to run
[`bfs.R`](bfs.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphtraversal/bfs/bfs.R
```
