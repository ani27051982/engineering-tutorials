# Floyd-Warshall

Shortest distances between **every pair** of vertices in one O(V^3) triple
loop. Handles negative weights; fails on negative cycles.

File: [`floyd-warshall.js`](floyd-warshall.js) · API: `floydWarshall(n, edges, directed)` →
n×n matrix, `null` where unreachable; throws `NegativeCycleError` on any negative cycle

## How it works
1. `d[i][i] = 0`, all other entries `null` (+∞).
2. Each edge sets `d[u][v] = min(d[u][v], w)` (both directions when undirected): parallel edges keep
   the cheapest, a positive self-loop never beats 0, a negative self-loop makes `d[u][u] < 0`.
3. For `k = 0 .. n-1` (OUTERMOST), for every `i`, `j`:
   `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`, treating `null` as +∞.
   Invariant: after stage k, `d[i][j]` is the shortest path whose intermediate vertices are all in `0..k`.
4. If some `d[i][i] < 0`, a negative cycle passes through i: throw.

```
0→1 (5), 0→3 (10), 1→2 (3), 2→3 (1)
row 0 after all stages: [0, 5, 8, 9]   (0→3 via 1 and 2 costs 9 < 10)
```

## Complexity
| Time | Space |
|---|---|
| O(V^3) | O(V^2) |

## When to use it
- Dense graphs or small V (a few hundred) where you need all pairs: routing tables, transitive closure.
- Sparse graphs with many vertices: run Dijkstra (or Johnson's algorithm) from every vertex instead.

## Usage
```js
import { floydWarshall } from './floyd-warshall.js';

floydWarshall(3, [[0, 1, 2], [1, 2, 3]], true);
// [[0, 2, 5], [null, 0, 3], [null, null, 0]]
floydWarshall(2, [[0, 1, -1]], false);   // throws NegativeCycleError
```

## Common mistakes
- Putting `k` in the inner loop: `d[i][k]` and `d[k][j]` are not final yet and some distances stay too large.
- Initialising unreachable pairs with a big number like `1e9` and adding two of them: overflow in
  typed languages, and fake "paths" with negative weights. Keep a real "no value".
- Ignoring the diagonal: a negative `d[i][i]` is the only negative-cycle signal.
- Overwriting a cheaper parallel edge with a later, more expensive one.

## How to run
`floyd-warshall.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/shortestpath/floydwarshall/floyd-warshall.js
```

## Related lessons
[bellmanford](../bellmanford/README.md) (row `s` of the matrix equals Bellman-Ford from `s`) ·
[dijkstra](../dijkstra/README.md)
