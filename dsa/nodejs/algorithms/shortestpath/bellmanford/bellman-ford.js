/**
 * Bellman-Ford single-source shortest paths (negative weights allowed).
 *
 * @module algorithms/shortestpath/bellmanford/bellman-ford
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList, checkVertex } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Thrown when a negative cycle makes shortest distances undefined
 * (you could loop around it forever and keep getting cheaper).
 * A subclass of `RangeError`, so callers that treat invalid input as a
 * `RangeError` catch it too.
 */
export class NegativeCycleError extends RangeError {
  /** @param {string} [message] */
  constructor(message = 'graph contains a negative cycle') {
    super(message);
    this.name = 'NegativeCycleError';
  }
}

/**
 * Bellman-Ford: shortest distances from `source` when weights may be negative.
 *
 * Arcs: every edge `u→v`; an undirected edge contributes `u→v` AND `v→u`, so a
 * negative undirected edge is itself a negative cycle (`u→v→u`).
 * 1. `dist[source] = 0`, every other distance unknown (`null`).
 * 2. Up to n - 1 rounds: relax every arc in edge order. A shortest path has at
 *    most n - 1 edges, and after round k every vertex whose shortest path has
 *    <= k edges is final, so n - 1 rounds suffice. Stop early when a round
 *    changes nothing. Never relax FROM an unknown distance (∞ + negative is
 *    still ∞; treating it as a number invents paths).
 * 3. One more round: if any distance can still drop, a negative cycle is
 *    REACHABLE from the source → {@link NegativeCycleError}. A negative cycle
 *    the source cannot reach does not matter (its vertices stay `null`).
 *
 * `null` (not -1, as in Dijkstra) marks unreachable vertices, because -1 is a
 * perfectly real distance once weights can be negative.
 *
 * Time O(V·E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v, w]` (or `[u, v]` for weight 1), w may be negative
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {Array<number | null>} distance per vertex, `null` when unreachable
 * @throws {RangeError} on an invalid vertex; {@link NegativeCycleError} on a reachable negative cycle
 */
export function bellmanFord(n, edges, directed, source) {
  buildAdjacencyList(n, edges, directed); // validates n and every endpoint
  checkVertex(n, source);
  /** @type {Array<[number, number, number]>} */
  const arcs = [];
  for (const [u, v, w = 1] of edges) {
    arcs.push([u, v, w]);
    if (!directed) arcs.push([v, u, w]);
  }
  /** @type {Array<number | null>} */
  const dist = new Array(n).fill(null);
  dist[source] = 0;

  /**
   * One relaxation round over every arc.
   * @returns {boolean} true if some distance improved
   */
  const relaxAll = () => {
    let changed = false;
    for (const [u, v, w] of arcs) {
      const du = dist[u];
      if (du === null) continue; // unreachable tail: nothing to relax from
      const dv = dist[v];
      if (dv === null || du + w < dv) {
        dist[v] = du + w;
        changed = true;
      }
    }
    return changed;
  };

  for (let round = 1; round < n; round += 1) if (!relaxAll()) break;
  if (relaxAll()) throw new NegativeCycleError('negative cycle reachable from the source');
  return dist;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link bellmanFord}: negative edge weights handled correctly, an
 * unreachable vertex (`null`), and the {@link NegativeCycleError} for a reachable negative cycle.
 *
 * Run from `dsa/nodejs`: `node algorithms/shortestpath/bellmanford/bellman-ford.js`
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

  console.log('== Bellman-Ford ==');
  const edges = [[0, 1, 4], [0, 2, 5], [1, 3, 3], [2, 1, -3], [3, 4, 2]];
  console.log(`directed graph: 6 vertices (vertex 5 unreachable), edges ${show(edges)}`);
  // The negative edge 2 -> 1 makes 0 -> 2 -> 1 (5 - 3 = 2) cheaper than 0 -> 1 (4).
  run('bellmanFord(directed, source 0)', () => bellmanFord(6, edges, true, 0));
  run('edge case: one vertex', () => bellmanFord(1, [], true, 0));
  // A cycle with total weight < 0 can be looped forever, so there is no shortest path.
  try {
    bellmanFord(3, [[0, 1, 1], [1, 2, -2], [2, 1, 1]], true, 0);
  } catch (err) {
    const kind = err instanceof NegativeCycleError ? 'NegativeCycleError' : 'other error';
    console.log(`negative cycle 1 -> 2 -> 1 (weight -1) -> ${kind}: ${err instanceof Error ? err.message : err}`);
  }
  run('error: source 3 in a 3-vertex graph', () => bellmanFord(3, [], true, 3));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
