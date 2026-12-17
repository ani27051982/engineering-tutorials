# Floyd-Warshall (R)

File: [`floyd_warshall.R`](floyd_warshall.R) · function `floyd_warshall(n, edges, directed)`

## What it is
Shortest path lengths between **all pairs** of vertices in one O(V³)
dynamic program. Negative weights are fine; a negative cycle makes the call
fail.

## How it works
1. Matrix `d`: 0 on the diagonal, the cheapest edge u -> v for each edge
   (both directions if undirected; parallel edges keep the minimum; a
   negative self-loop makes `d[u, u] < 0`), "infinity" elsewhere.
2. For k = 0, 1, ..., n-1 (OUTERMOST), for every pair (i, j):
   `d[i, j] = min(d[i, j], d[i, k] + d[k, j])`.
3. If any `d[i, i] < 0`, there is a negative cycle somewhere: error.
4. "Infinity" becomes `NA`.

Invariant after step k: `d[i, j]` is the shortest path from i to j whose
intermediate vertices all lie in {0..k}. That is why k must be the outer
loop. In R the loop over j is written as one vectorised `pmin()` over a row.

## Complexity
| Time | Extra space |
|---|---|
| O(V³) | O(V²) |

## When to use it
Dense graphs or small n (up to a few hundred vertices) when you need every
pair: routing tables, transitive closure, "how far is everything from
everything". For one source on a sparse graph, use Dijkstra or Bellman-Ford.

## API
`floyd_warshall(n, edges, directed)`: n x n numeric matrix, row i + 1 and
column j + 1 for vertices i and j, `NA` = unreachable; a 0 x 0 matrix for
n = 0. Any negative cycle → `tutorial_value_error`; invalid graph →
`tutorial_error`.

## Usage
```r
source("load_all.R")
floyd_warshall(3, list(c(0, 1, 2), c(1, 2, 3)), directed = TRUE)
#      [,1] [,2] [,3]
# [1,]    0    2    5
# [2,]   NA    0    3
# [3,]   NA   NA    0
```

## Common mistakes
* Putting k in an inner loop (`floyd_warshall_k_loop_not_outermost`): some
  paths are combined before their parts are final.
* Initialising a parallel edge by overwriting instead of taking the minimum.
* Adding to "infinity" in fixed-width integers (overflow); R's `Inf` is safe.

## How to run
[`floyd_warshall.R`](floyd_warshall.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/shortestpath/floydwarshall/floyd_warshall.R
```

## Related lessons
[bellmanford](../bellmanford/README.md), [dijkstra](../dijkstra/README.md).
