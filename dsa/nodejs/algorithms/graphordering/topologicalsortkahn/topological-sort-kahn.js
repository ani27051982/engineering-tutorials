/**
 * Topological sort by Kahn's algorithm on plain graph inputs.
 *
 * @module algorithms/graphordering/topologicalsortkahn/topological-sort-kahn
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList, inDegrees } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Topological order by Kahn's algorithm: repeatedly take a vertex with no
 * remaining incoming edges. The FIFO queue is seeded with zero in-degree
 * vertices in ascending id, which makes the result deterministic.
 * The edges are always read as DIRECTED (`[u, v]` means u must come before v);
 * a topological order of an undirected graph does not exist.
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges directed `[u, v]` (a weight, if any, is ignored)
 * @returns {number[]} a topological order, or `[]` if the graph has a cycle
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function topologicalSortKahn(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  const inDegree = inDegrees(n, edges);
  /** @type {Queue<number>} */
  const queue = new Queue();
  for (let v = 0; v < n; v += 1) if (inDegree[v] === 0) queue.enqueue(v);

  const order = [];
  while (!queue.isEmpty()) {
    const u = queue.dequeue();
    order.push(u);
    for (const { to } of adjacency[u]) {
      inDegree[to] -= 1;
      if (inDegree[to] === 0) queue.enqueue(to);
    }
  }
  // Vertices on (or behind) a cycle never reach in-degree 0, so they are missing from `order`.
  return order.length === n ? order : [];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link topologicalSortKahn}: a course-prerequisite DAG, vertices with no
 * edges, a cycle (no order) and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js`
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

  console.log("== Topological sort (Kahn's algorithm) ==");
  // u -> v means "u before v": 0 = intro, 1 = data structures, 2 = discrete maths, 3 = algorithms.
  const prereqs = [[0, 1], [0, 2], [1, 3], [2, 3]];
  // Start from every vertex with in-degree 0; removing one may free its successors.
  run(`topologicalSortKahn(4, ${show(prereqs)})`, () => topologicalSortKahn(4, prereqs));
  run('no edges, 3 vertices (ascending)', () => topologicalSortKahn(3, []));
  // In a cycle no vertex ever reaches in-degree 0, so fewer than n vertices come out.
  run('cycle 0 -> 1 -> 2 -> 0 (no order)', () => topologicalSortKahn(3, [[0, 1], [1, 2], [2, 0]]));
  run('edge case: no vertices', () => topologicalSortKahn(0, []));
  run('error: edge [0, 3] with 3 vertices', () => topologicalSortKahn(3, [[0, 3]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
