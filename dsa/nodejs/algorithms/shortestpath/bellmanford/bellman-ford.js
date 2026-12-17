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
