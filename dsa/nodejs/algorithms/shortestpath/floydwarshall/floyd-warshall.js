/**
 * Floyd-Warshall all-pairs shortest paths.
 *
 * @module algorithms/shortestpath/floydwarshall/floyd-warshall
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { NegativeCycleError } from '../bellmanford/bellman-ford.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Floyd-Warshall: the shortest distance between EVERY pair of vertices.
 *
 * Dynamic programming over "allowed intermediate vertices": after processing
 * k, `d[i][j]` is the shortest i→j distance using only intermediate vertices
 * `0..k`. Allowing vertex k as well either keeps the old path or goes through
 * k: `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`. That is why `k` MUST be the
 * outermost loop: `d[i][k]` and `d[k][j]` have to be final for stage k-1.
 *
 * Initialisation: `d[i][i] = 0`, everything else unknown (`null` = +∞); each
 * edge sets `d[u][v] = min(d[u][v], w)` (both directions when undirected), so
 * parallel edges keep the cheapest, a positive self-loop never beats 0 and a
 * negative self-loop makes `d[u][u] < 0`.
 * Afterwards, any `d[i][i] < 0` means a negative cycle through i: the whole
 * call fails with {@link NegativeCycleError}, even if some vertices cannot
 * reach the cycle (one simple rule; their rows would be fine, others garbage).
 *
 * Time O(V^3), space O(V^2).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v, w]` (or `[u, v]` for weight 1), w may be negative
 * @param {boolean} directed when false every edge goes both ways
 * @returns {Array<Array<number | null>>} `d[i][j]` = distance, `null` if j is unreachable from i;
 *   `[]` when `n` is 0
 * @throws {RangeError} on an invalid vertex; {@link NegativeCycleError} on any negative cycle
 */
export function floydWarshall(n, edges, directed) {
  buildAdjacencyList(n, edges, directed); // validates n and every endpoint
  /** @type {Array<Array<number | null>>} */
  const d = Array.from({ length: n }, (_, i) => Array.from({ length: n }, (__, j) => (i === j ? 0 : null)));
  for (const [u, v, w = 1] of edges) {
    const pairs = directed ? [[u, v]] : [[u, v], [v, u]];
    for (const [a, b] of pairs) {
      const current = d[a][b];
      if (current === null || w < current) d[a][b] = w;
    }
  }
  for (let k = 0; k < n; k += 1) {
    for (let i = 0; i < n; i += 1) {
      const ik = d[i][k];
      if (ik === null) continue; // i cannot reach k: k cannot help any i→j path
      for (let j = 0; j < n; j += 1) {
        const kj = d[k][j];
        if (kj === null) continue;
        const ij = d[i][j];
        if (ij === null || ik + kj < ij) d[i][j] = ik + kj;
      }
    }
  }
  for (let i = 0; i < n; i += 1) {
    if (/** @type {number} */ (d[i][i]) < 0) throw new NegativeCycleError(`negative cycle through vertex ${i}`);
  }
  return d;
}
