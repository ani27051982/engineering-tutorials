/**
 * Argument checks shared by both graph representations, so they reject
 * exactly the same inputs (the fixtures run every script against both).
 *
 * Not re-exported from the topic barrel: an implementation detail.
 *
 * @module datastructures/graph/graph-checks
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {number} n vertex count
 * @throws {RangeError} unless `n` is a non-negative integer
 */
export function checkVertexCount(n) {
  if (!Number.isInteger(n) || n < 0) throw new RangeError(`vertex count must be an integer >= 0, got ${n}`);
}

/**
 * @param {number} u vertex
 * @param {number} n vertex count
 * @throws {RangeError} unless `0 <= u < n`
 */
export function checkGraphVertex(u, n) {
  if (!Number.isInteger(u) || u < 0 || u >= n) throw new RangeError(`vertex ${u} out of range [0, ${n})`);
}

/**
 * Checks both endpoints and refuses self-loops: the graph is SIMPLE, and an
 * adjacency matrix could not tell a self-loop's two endpoints apart anyway.
 * @param {number} u
 * @param {number} v
 * @param {number} n
 * @throws {RangeError}
 */
export function checkNewEdge(u, v, n) {
  checkGraphVertex(u, n);
  checkGraphVertex(v, n);
  if (u === v) throw new RangeError(`self-loop ${u} -> ${v} is not allowed in a simple graph`);
}
