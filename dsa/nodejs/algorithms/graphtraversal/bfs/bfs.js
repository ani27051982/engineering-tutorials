/**
 * Breadth-first search on plain graph inputs.
 *
 * @module algorithms/graphtraversal/bfs/bfs
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList, checkVertex } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Breadth-first search: visits vertices in order of hop distance from `source`.
 * Uses the tutorial circular-buffer {@link Queue} (FIFO is what makes it "breadth" first).
 * A vertex is marked seen when it is ENQUEUED, not when dequeued, so it is queued once.
 * Neighbours are taken in adjacency (edge insertion) order.
 * Time O(V + E), space O(V + E) including the adjacency lists.
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights are ignored)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} visit order of every vertex reachable from `source`
 * @throws {RangeError} if `n`, an edge endpoint or `source` is invalid
 */
export function bfs(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  const seen = new Array(n).fill(false);
  const order = [];
  /** @type {Queue<number>} */
  const queue = new Queue();
  seen[source] = true;
  queue.enqueue(source);
  while (!queue.isEmpty()) {
    const u = queue.dequeue();
    order.push(u);
    for (const { to } of adjacency[u]) {
      if (!seen[to]) {
        seen[to] = true;
        queue.enqueue(to);
      }
    }
  }
  return order;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link bfs}: visit order on a small undirected graph, the same edges read as
 * directed, an unreachable part, a single vertex and the error for a bad source.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphtraversal/bfs/bfs.js`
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

  console.log('== Breadth-first search ==');
  //   0 - 1 - 3
  //   |   |
  //   2 - 4      5 (isolated)
  const edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 4]];
  console.log(`graph: 6 vertices, edges ${show(edges)}`);
  // Level by level: 0, then its neighbours 1 and 2, then 3 and 4 (two hops away).
  run('bfs(undirected, source 0)', () => bfs(6, edges, false, 0));
  run('bfs(directed, source 1) (only forward edges)', () => bfs(6, edges, true, 1));
  run('bfs(undirected, source 5) (isolated vertex)', () => bfs(6, edges, false, 5));
  run('edge case: one vertex, no edges', () => bfs(1, [], false, 0));
  run('error: source 9 in a 6-vertex graph', () => bfs(6, edges, false, 9));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
