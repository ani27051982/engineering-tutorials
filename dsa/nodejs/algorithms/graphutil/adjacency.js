/**
 * Support code shared by the graph algorithm lessons (not a lesson itself):
 * turns the plain inputs every graph lesson takes (`n`, an edge list and a
 * `directed` flag) into adjacency lists.
 *
 * Vertices are the integers `0 .. n-1`. `adjacency[u]` is a list of
 * `{ to, weight }` edges kept in INSERTION ORDER; traversal orders depend on it,
 * which is what lets every language in this repo produce identical results.
 * An undirected edge is appended to both endpoints' lists at the moment it is
 * read, so `[[0, 1], [0, 2]]` gives `adjacency[0] = [1, 2]` and `adjacency[1] = [0]`.
 *
 * @module algorithms/graphutil/adjacency
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} Edge
 * @property {number} to     destination vertex
 * @property {number} weight edge weight (1 when the input edge has no third element)
 */

/**
 * An input edge `[u, v]` (weight 1) or `[u, v, w]`.
 * @typedef {readonly [number, number] | readonly [number, number, number] | readonly number[]} InputEdge
 */

/** Distance reported by shortest-path lessons for a vertex the source cannot reach. */
export const UNREACHABLE = -1;

/**
 * Throws unless `n` is a valid vertex count.
 * @param {number} n
 * @returns {void}
 * @throws {RangeError} if `n` is not a non-negative integer
 */
export function checkVertexCount(n) {
  if (!Number.isInteger(n) || n < 0) {
    throw new RangeError(`vertex count must be a non-negative integer, got ${n}`);
  }
}

/**
 * Throws unless `v` is a vertex id of a graph with `n` vertices.
 * @param {number} n vertex count
 * @param {number} v vertex id
 * @returns {void}
 * @throws {RangeError} if `v` is not an integer in `0 .. n-1`
 */
export function checkVertex(n, v) {
  if (!Number.isInteger(v) || v < 0 || v >= n) {
    throw new RangeError(`vertex ${v} out of range 0..${n - 1}`);
  }
}

/**
 * Builds adjacency lists from an edge list.
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]`; weight defaults to 1
 * @param {boolean} [directed=false] when false every edge is stored in both directions
 * @returns {Edge[][]} `adjacency[u]` = outgoing edges of `u` in insertion order
 * @throws {RangeError} if `n` or a vertex id is invalid
 */
export function buildAdjacencyList(n, edges, directed = false) {
  checkVertexCount(n);
  /** @type {Edge[][]} */
  const adjacency = Array.from({ length: n }, () => []);
  for (const [u, v, weight = 1] of edges) {
    checkVertex(n, u);
    checkVertex(n, v);
    adjacency[u].push({ to: v, weight });
    if (!directed) adjacency[v].push({ to: u, weight });
  }
  return adjacency;
}

/**
 * In-degree of every vertex of a DIRECTED edge list (the number of edges ending at it).
 * Time O(V + E), space O(V).
 * @param {number} n vertex count
 * @param {ReadonlyArray<InputEdge>} edges
 * @returns {number[]}
 * @throws {RangeError} if `n` or a vertex id is invalid
 */
export function inDegrees(n, edges) {
  checkVertexCount(n);
  const degree = new Array(n).fill(0);
  for (const [u, v] of edges) {
    checkVertex(n, u);
    checkVertex(n, v);
    degree[v] += 1;
  }
  return degree;
}
