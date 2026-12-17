# Dijkstra's algorithm (R)

File: [`dijkstra.R`](dijkstra.R) · function `dijkstra(n, edges, directed, source)`

## What it is
Shortest path lengths from one source to every vertex of a graph whose edge
weights are **non-negative**.

## How it works
1. Set every distance to infinity except the source (0); push (0, source)
   onto a min-heap (`GraphMinHeap` from `algorithms/graphutil`).
2. Pop the entry with the smallest distance. If its vertex is already
   finished, skip it (a stale entry: **lazy deletion**).
3. Mark the vertex finished: its distance is now final, because every other
   route would go through a vertex that is at least as far away.
4. **Relax** each outgoing edge (u, v, w): if `dist[u] + w < dist[v]`, store
   the shorter distance and push (dist[v], v).
5. When the heap is empty, report infinity as `-1`.

## Complexity
O((V + E) log V) time with a binary heap, O(V + E) space.

## When to use it
Road networks, network routing, any weighted shortest path problem without
negative edges. With negative edges use Bellman-Ford; with all weights 1 a
plain BFS is simpler.

## API
`dijkstra(n, edges, directed, source)`: numeric vector of length `n`, `-1`
for unreachable vertices. Edges `c(u, v, w)`; a missing `w` means 1.
Negative weight → `tutorial_value_error`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1, 4), c(0, 2, 1), c(2, 1, 2), c(1, 3, 1))
dijkstra(5, edges, directed = TRUE, source = 0)   # 0 3 1 4 -1
```

## Common mistakes
* Negative weights: a vertex popped as "final" can later get shorter.
* Not skipping stale heap entries, which relaxes edges with outdated distances.
* Marking a vertex finished when it is pushed instead of when it is popped.

## How to run
[`dijkstra.R`](dijkstra.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/shortestpath/dijkstra/dijkstra.R
```
