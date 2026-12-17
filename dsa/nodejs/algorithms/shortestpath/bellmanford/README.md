# Bellman-Ford

Single-source shortest paths that, unlike Dijkstra, work with **negative edge
weights**, and detect negative cycles (a loop with negative total, around
which "shortest" stops meaning anything).

File: [`bellman-ford.js`](bellman-ford.js) · API: `bellmanFord(n, edges, directed, source)` →
distance per vertex, `null` when unreachable; `NegativeCycleError` (a `RangeError`)

## How it works
1. Arcs: every edge `u→v`; an undirected edge gives both `u→v` and `v→u`.
2. `dist[source] = 0`, every other distance `null` (unknown, i.e. +∞).
3. Repeat up to `n - 1` rounds: relax every arc in edge order,
   `dist[v] = min(dist[v], dist[u] + w)`, skipping arcs whose tail `u` is still `null`.
   Stop early if a round changes nothing.
4. One extra round: if anything still improves, a negative cycle is reachable → throw.

Why n - 1 rounds: a shortest path visits each vertex at most once, so it has at most n - 1 edges,
and round k fixes every vertex whose shortest path has k edges (in any edge order).

```
edges 0→1 (4), 0→2 (5), 1→2 (-3), 2→3 (2), source 0
round 1: d = [0, 4, 1, 3]   round 2: no change → [0, 4, 1, 3]
```

## Complexity
| Time | Space |
|---|---|
| O(V·E) (O(E) per round, early exit on stable rounds) | O(V + E) |

## When to use it
- Negative weights (currency arbitrage, costs with rebates, difference constraints).
- Detecting negative cycles reachable from a source.
- Non-negative weights only: Dijkstra is much faster (O((V + E) log V)).

## Usage
```js
import { bellmanFord } from './bellman-ford.js';

bellmanFord(4, [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]], true, 0);  // [0, 4, 1, 3]
bellmanFord(3, [[0, 1, 1]], true, 0);                                    // [0, 1, null]
bellmanFord(2, [[0, 1, -1]], false, 0);                                  // throws NegativeCycleError
```

## Common mistakes
- Marking unreachable vertices with -1: with negative weights -1 is a real distance. Use `null`.
- Relaxing from an unreachable vertex (`Infinity + (-5)` is still `Infinity` in JS, but in
  integer languages `MAX + w` wraps or "beats" real distances): unreachable negative cycles then
  look reachable.
- Doing a single pass: edges listed "backwards" need several rounds.
- Forgetting that an undirected negative edge is a negative cycle by itself.

## How to run
`bellman-ford.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/shortestpath/bellmanford/bellman-ford.js
```

## Related lessons
[dijkstra](../dijkstra/README.md) (faster, non-negative weights) ·
[floydwarshall](../floydwarshall/README.md) (all pairs)
