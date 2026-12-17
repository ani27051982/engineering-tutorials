/**
 * Dijkstra's single-source shortest paths on plain graph inputs.
 *
 * @module algorithms/shortestpath/dijkstra/dijkstra
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList, checkVertex, UNREACHABLE } from '../../graphutil/adjacency.js';
import { MinHeap } from '../../graphutil/min-heap.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Dijkstra's single-source shortest paths with a binary heap ("lazy deletion":
 * a vertex may sit in the heap several times; stale entries are skipped on pop).
 * Correct only for non-negative weights: once a vertex is popped its distance
 * is final, which a negative edge could later undercut.
 * Time O((V + E) log V), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v, w]` (or `[u, v]` for weight 1)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} distance per vertex, {@link UNREACHABLE} (-1) when unreachable
 * @throws {RangeError} on an invalid vertex or a negative edge weight
 */
export function dijkstra(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  if (edges.some(([, , w = 1]) => w < 0)) throw new RangeError('dijkstra requires non-negative edge weights');
  const dist = new Array(n).fill(Infinity);
  const done = new Array(n).fill(false);
  /** @type {MinHeap<number>} */
  const heap = new MinHeap();
  dist[source] = 0;
  heap.push(0, source);
  while (heap.size() > 0) {
    const [d, u] = /** @type {[number, number]} */ (heap.pop());
    if (done[u]) continue; // stale entry: u was already settled with a smaller distance
    done[u] = true;
    for (const { to, weight } of adjacency[u]) {
      const candidate = d + weight;
      if (candidate < dist[to]) {
        dist[to] = candidate;
        heap.push(candidate, to);
      }
    }
  }
  return dist.map((d) => (d === Infinity ? UNREACHABLE : d));
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link dijkstra}: distances on a small weighted graph (where the direct edge
 * is not the shortest path), directed edges, an unreachable vertex and the negative-weight error.
 *
 * Run from `dsa/nodejs`: `node algorithms/shortestpath/dijkstra/dijkstra.js`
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

  console.log("== Dijkstra's shortest paths ==");
  const edges = [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1], [2, 3, 5]];
  console.log(`graph: 5 vertices (4 is isolated), weighted edges ${show(edges)}`);
  // 0 -> 1 costs 4 directly but 3 via 2 (1 + 2): the heap settles 2 first and relaxes 1.
  run('dijkstra(undirected, source 0)', () => dijkstra(5, edges, false, 0));
  // -1 marks a vertex that cannot be reached.
  run('dijkstra(directed, source 1)', () => dijkstra(5, edges, true, 1));
  run('edge case: one vertex', () => dijkstra(1, [], false, 0));
  // A negative edge breaks the "settled once, final forever" argument, so it is refused.
  run('error: negative weight [0, 1, -2]', () => dijkstra(2, [[0, 1, -2]], true, 0));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
