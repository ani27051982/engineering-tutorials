/**
 * Cycle detection in directed and undirected multigraphs.
 *
 * @module algorithms/graphtraversal/cycledetection/has-cycle
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/** DFS colours for the directed check. */
const WHITE = 0; // not visited yet
const GREY = 1; // on the current DFS path (recursion stack)
const BLACK = 2; // finished: every vertex reachable from it was explored

/**
 * Whether the graph contains a cycle. Parallel edges and self-loops are kept
 * (multigraph); weights are ignored.
 *
 * **Directed**: DFS with three colours from every still-white vertex 0..n-1.
 * Reaching a GREY vertex means we found a path back to a vertex on the current
 * DFS path: a cycle. Reaching a BLACK vertex is harmless (the diamond
 * `0→1→3, 0→2→3` reaches 3 twice but has no cycle); a plain "visited" flag
 * cannot tell the two apart. A self-loop `u→u` meets u while it is grey.
 *
 * **Undirected**: DFS that remembers the EDGE it arrived by (its index in
 * `edges`) and refuses to walk back along that one edge only. Any other edge to
 * an already visited vertex closes a cycle. Skipping the edge, not the parent
 * vertex, is what makes two parallel edges `u–v` count as a cycle (u→v on one,
 * back on the other) while a single edge does not. A self-loop is a cycle.
 *
 * Starting from every vertex (not just 0) finds cycles in any component.
 * Recursion depth is at most V (Node's stack holds roughly 10,000 frames).
 *
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]`
 * @param {boolean} directed
 * @returns {boolean}
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function hasCycle(n, edges, directed) {
  return directed ? hasDirectedCycle(n, edges) : hasUndirectedCycle(n, edges);
}

/**
 * Three-colour DFS (see {@link hasCycle}).
 * @param {number} n
 * @param {ReadonlyArray<InputEdge>} edges
 * @returns {boolean}
 */
function hasDirectedCycle(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  const colour = new Array(n).fill(WHITE);
  /**
   * @param {number} u
   * @returns {boolean} true if a cycle is reachable from u
   */
  const visit = (u) => {
    colour[u] = GREY;
    for (const { to } of adjacency[u]) {
      if (colour[to] === GREY) return true; // back edge
      if (colour[to] === WHITE && visit(to)) return true;
    }
    colour[u] = BLACK;
    return false;
  };
  for (let s = 0; s < n; s += 1) if (colour[s] === WHITE && visit(s)) return true;
  return false;
}

/**
 * DFS that skips only the edge it arrived by (see {@link hasCycle}).
 * @param {number} n
 * @param {ReadonlyArray<InputEdge>} edges
 * @returns {boolean}
 */
function hasUndirectedCycle(n, edges) {
  buildAdjacencyList(n, edges, false); // validates n and every endpoint before any work
  // incident[u] = [neighbour, edge index] pairs, in edge order (a self-loop appears twice).
  /** @type {Array<Array<[number, number]>>} */
  const incident = Array.from({ length: n }, () => []);
  edges.forEach(([u, v], index) => {
    incident[u].push([v, index]);
    incident[v].push([u, index]);
  });
  const seen = new Array(n).fill(false);
  /**
   * @param {number} u
   * @param {number} viaEdge index of the edge we arrived by, -1 for a DFS root
   * @returns {boolean}
   */
  const visit = (u, viaEdge) => {
    seen[u] = true;
    for (const [to, index] of incident[u]) {
      if (index === viaEdge) continue; // don't walk straight back along the same edge
      if (seen[to] || visit(to, index)) return true;
    }
    return false;
  };
  for (let s = 0; s < n; s += 1) if (!seen[s] && visit(s, -1)) return true;
  return false;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link hasCycle}: directed (three colours) and undirected (skip the arrival
 * edge) graphs, the diamond that is NOT a cycle, parallel edges, a self-loop and an error.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphtraversal/cycledetection/has-cycle.js`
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

  console.log('== Cycle detection ==');
  run('directed 0->1->2->0', () => hasCycle(3, [[0, 1], [1, 2], [2, 0]], true));
  // Two paths into 3 are not a cycle: 3 is BLACK (finished) the second time, not GREY.
  run('directed diamond 0->1->3, 0->2->3', () => hasCycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], true));
  run('undirected path 0-1-2', () => hasCycle(3, [[0, 1], [1, 2]], false));
  run('undirected triangle 0-1-2-0', () => hasCycle(3, [[0, 1], [1, 2], [2, 0]], false));
  // Two parallel edges u-v ARE a cycle in a multigraph: go on one, come back on the other.
  run('undirected parallel edges 0-1, 0-1', () => hasCycle(2, [[0, 1], [0, 1]], false));
  run('self-loop 0->0', () => hasCycle(1, [[0, 0]], true));
  run('edge case: no vertices', () => hasCycle(0, [], true));
  run('error: negative vertex count', () => hasCycle(-1, [], true));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
