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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link floydWarshall}: the all-pairs distance matrix of a small directed
 * graph (with a negative edge and an unreachable pair), and the negative-cycle error.
 *
 * Run from `dsa/nodejs`: `node algorithms/shortestpath/floydwarshall/floyd-warshall.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Floyd-Warshall (all pairs) ==');
  const edges = [[0, 1, 3], [1, 2, -2], [0, 2, 4], [2, 3, 2]];
  console.log(`directed graph: 4 vertices, edges ${show(edges)}`);
  // After round k, d[i][j] is the best path using only intermediate vertices 0..k.
  const d = floydWarshall(4, edges, true);
  d.forEach((row, i) => console.log(`from ${i} -> ${show(row)} (null = unreachable)`));
  run('edge case: no vertices', () => floydWarshall(0, [], true));
  run('error: negative cycle 0 -> 1 -> 0', () => floydWarshall(2, [[0, 1, 1], [1, 0, -2]], true));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
