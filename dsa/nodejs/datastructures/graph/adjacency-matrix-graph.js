/**
 * Graph stored as an ADJACENCY MATRIX: an n x n grid of booleans where
 * `matrix[u][v]` says whether the edge `u -> v` exists. Checking or changing
 * one edge is O(1), but the grid costs O(n^2) memory however few edges there
 * are, and listing a vertex's neighbours scans a whole row (O(n)). Good for
 * small or dense graphs, and for algorithms such as Floyd-Warshall that read
 * the grid directly.
 *
 * Same simple, unweighted graph and the SAME interface as
 * {@link AdjacencyListGraph}: no self-loops (the diagonal stays false), no
 * parallel edges (a cell can only be true once anyway). An undirected edge sets
 * both `matrix[u][v]` and `matrix[v][u]`, so the matrix is symmetric.
 *
 * @module datastructures/graph/adjacency-matrix-graph
 *
 * @author Animesh Kumar Dubey
 */
import { checkGraphVertex, checkNewEdge, checkVertexCount } from './graph-checks.js';

/**
 * Simple unweighted graph on an adjacency matrix.
 *
 * | operation                      | time   |
 * |--------------------------------|--------|
 * | addEdge / removeEdge / hasEdge | O(1)   |
 * | neighbors / degree / inDegree  | O(n)   |
 * | edges                          | O(n^2) |
 * | space                          | O(n^2) |
 */
export class AdjacencyMatrixGraph {
  /** @type {Uint8Array[]} one row per vertex; 1 = edge */
  #matrix;
  #directed;
  #edgeCount = 0;

  /**
   * @param {number} n number of vertices (`0..n-1`)
   * @param {boolean} [directed] default false
   * @throws {RangeError} if `n` is negative or not an integer
   */
  constructor(n, directed = false) {
    checkVertexCount(n);
    // Uint8Array: one byte per cell and zero-initialised ("no edge").
    this.#matrix = Array.from({ length: n }, () => new Uint8Array(n));
    this.#directed = Boolean(directed);
  }

  /**
   * Adds the edge `u -> v` (and `v -> u` when undirected). O(1).
   * @param {number} u
   * @param {number} v
   * @returns {boolean} false if the edge already existed
   * @throws {RangeError} on an out-of-range vertex or a self-loop
   */
  addEdge(u, v) {
    checkNewEdge(u, v, this.#matrix.length);
    if (this.#matrix[u][v] === 1) return false;
    this.#matrix[u][v] = 1;
    if (!this.#directed) this.#matrix[v][u] = 1;
    this.#edgeCount += 1;
    return true;
  }

  /**
   * Removes the edge (both cells when undirected). O(1).
   * @param {number} u
   * @param {number} v
   * @returns {boolean} true if it existed
   * @throws {RangeError} on an out-of-range vertex
   */
  removeEdge(u, v) {
    this.#checkPair(u, v);
    if (this.#matrix[u][v] === 0) return false;
    this.#matrix[u][v] = 0;
    if (!this.#directed) this.#matrix[v][u] = 0;
    this.#edgeCount -= 1;
    return true;
  }

  /**
   * True if the edge `u -> v` exists. O(1).
   * @param {number} u
   * @param {number} v
   * @returns {boolean}
   * @throws {RangeError} on an out-of-range vertex
   */
  hasEdge(u, v) {
    this.#checkPair(u, v);
    return this.#matrix[u][v] === 1;
  }

  /**
   * Neighbours of `u` (out-neighbours when directed), ascending: a scan of row
   * `u` from left to right is naturally sorted. O(n).
   * @param {number} u
   * @returns {number[]}
   * @throws {RangeError} on an out-of-range vertex
   */
  neighbors(u) {
    checkGraphVertex(u, this.#matrix.length);
    const out = [];
    const row = this.#matrix[u];
    for (let v = 0; v < row.length; v += 1) if (row[v] === 1) out.push(v);
    return out;
  }

  /**
   * Undirected: number of neighbours. Directed: out-degree (row sum). O(n).
   * @param {number} u
   * @returns {number}
   * @throws {RangeError} on an out-of-range vertex
   */
  degree(u) {
    checkGraphVertex(u, this.#matrix.length);
    return this.#matrix[u].reduce((sum, cell) => sum + cell, 0);
  }

  /**
   * Directed: edges into `u` (column sum). Undirected: same as `degree(u)`. O(n).
   * @param {number} u
   * @returns {number}
   * @throws {RangeError} on an out-of-range vertex
   */
  inDegree(u) {
    checkGraphVertex(u, this.#matrix.length);
    let count = 0;
    for (const row of this.#matrix) count += row[u];
    return count;
  }

  /**
   * Every edge as `[u, v]`, sorted lexicographically; an undirected edge is
   * listed once, with `u < v` (the upper triangle of the symmetric matrix). O(n^2).
   * @returns {Array<[number, number]>}
   */
  edges() {
    /** @type {Array<[number, number]>} */
    const out = [];
    const n = this.#matrix.length;
    for (let u = 0; u < n; u += 1) {
      for (let v = this.#directed ? 0 : u + 1; v < n; v += 1) {
        if (this.#matrix[u][v] === 1) out.push([u, v]);
      }
    }
    return out;
  }

  /**
   * Number of vertices. O(1).
   * @returns {number}
   */
  vertexCount() {
    return this.#matrix.length;
  }

  /**
   * Number of edges (an undirected edge counts once). O(1).
   * @returns {number}
   */
  edgeCount() {
    return this.#edgeCount;
  }

  /**
   * True for a directed graph. O(1).
   * @returns {boolean}
   */
  isDirected() {
    return this.#directed;
  }

  /**
   * @param {number} u
   * @param {number} v
   */
  #checkPair(u, v) {
    checkGraphVertex(u, this.#matrix.length);
    checkGraphVertex(v, this.#matrix.length);
  }
}
