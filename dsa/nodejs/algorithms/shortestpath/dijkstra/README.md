# Dijkstra's shortest paths

Single-source shortest distances in a graph with **non-negative** edge weights.
Always settle the unsettled vertex with the smallest tentative distance, using a
binary min-heap ([`graphutil/min-heap.js`](../../graphutil/min-heap.js)).

File: [`dijkstra.js`](dijkstra.js) · API: `dijkstra(n, edges, directed, source)` →
distance per vertex, `-1` (`UNREACHABLE`) where there is no path

## How it works
1. `dist[source] = 0`, every other distance infinity; push `(0, source)` on the heap.
2. Pop the smallest `(d, u)`. If `u` is already settled, skip it (a stale entry: "lazy deletion").
3. Settle `u`; for each edge `u -> v` with weight `w`, if `d + w < dist[v]`, set
   `dist[v] = d + w` and push `(dist[v], v)`.
4. When the heap is empty, report infinity as `-1`.

## Complexity
Time O((V + E) log V), space O(V + E).

## When to use it
- Road networks, routing, any weighted shortest path with weights >= 0.
- Negative weights need [Bellman-Ford](../bellmanford/README.md); all-pairs needs
  [Floyd-Warshall](../floydwarshall/README.md).

## Usage
```js
import { dijkstra } from './dijkstra.js';

dijkstra(5, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1]], true, 0);   // [0, 3, 1, 4, -1]
dijkstra(2, [[0, 1, -1]], true, 0);                                   // throws RangeError
```

## Common mistakes
- Running it with negative weights: a settled distance can later be undercut, so results are wrong (here: `RangeError`).
- Not skipping stale heap entries (`if (done[u]) continue`): correct but slow.
- Using a linear scan for the minimum: O(V^2), fine for dense graphs but not sparse ones.
- Returning `Infinity` where the shared fixtures expect `-1`.

## How to run
`dijkstra.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/shortestpath/dijkstra/dijkstra.js
```
