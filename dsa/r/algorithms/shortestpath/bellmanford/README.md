# Bellman-Ford (R)

File: [`bellman_ford.R`](bellman_ford.R) · function `bellman_ford(n, edges, directed, source)`

## What it is
Single-source shortest path lengths that, unlike Dijkstra, work with
**negative** edge weights, and that detect a negative cycle reachable from
the source (where "shortest" stops making sense: going round once more is
always cheaper).

## How it works
1. Turn the edges into arcs u -> v in edge order; an undirected edge gives
   both u -> v and v -> u (so a negative undirected edge is a negative cycle).
2. `dist[source] = 0`, every other distance unknown (`NA`).
3. Repeat up to n - 1 rounds: relax every arc, i.e. if `dist[u]` is known and
   `dist[u] + w < dist[v]` (or `dist[v]` unknown), set `dist[v]`. Skip arcs
   whose tail is still unknown. Stop early when a round changes nothing.
4. One more round: if anything still improves, a negative cycle is reachable
   from the source → error.

Why n - 1 rounds: a shortest path without cycles has at most n - 1 edges, and
after round r every distance is at most the best path using r edges.

## Complexity
| Time | Extra space |
|---|---|
| O(V·E) | O(V + E) |

## When to use it
Graphs with negative weights (currency arbitrage, costs with rebates), or
when you need to *detect* negative cycles. With non-negative weights,
Dijkstra is much faster.

## API
`bellman_ford(n, edges, directed, source)`: numeric vector of length n,
`NA` for unreachable vertices (not -1: with negative weights -1 is a real
distance). Reachable negative cycle → `tutorial_value_error`; invalid graph
or source → `tutorial_error`. A missing weight means 1.

## Usage
```r
source("load_all.R")
bellman_ford(4, list(c(0, 1, 4), c(0, 2, 5), c(1, 2, -3), c(2, 3, 2)), directed = TRUE, source = 0)  # 0 4 1 3
bellman_ford(3, list(c(1, 2, -2), c(2, 1, 1)), directed = TRUE, source = 0)  # 0 NA NA (cycle unreachable)
```

## Common mistakes
* Relaxing from an unreachable vertex: "infinity + negative weight" looks
  like an improvement in fixed-width integers
  (`bellman_ford_relaxes_from_unreachable_vertex`).
* One round only: correct only when the edges happen to be listed in path
  order (`bellman_ford_single_pass`).
* Forgetting that an undirected negative edge is a negative cycle.
* Using -1 for "unreachable".

## How to run
[`bellman_ford.R`](bellman_ford.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/shortestpath/bellmanford/bellman_ford.R
```

## Related lessons
[dijkstra](../dijkstra/README.md), [floydwarshall](../floydwarshall/README.md).
