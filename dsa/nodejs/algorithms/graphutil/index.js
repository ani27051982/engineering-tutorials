/**
 * Graph support code (not a lesson). Lessons import from here directly;
 * it is deliberately NOT re-exported by `algorithms/index.js`, so its names
 * (e.g. `MinHeap`, `UnionFind`) can never clash with the data-structure lessons.
 * @module algorithms/graphutil
 *
 * @author Animesh Kumar Dubey
 */
export {
  UNREACHABLE, checkVertexCount, checkVertex, buildAdjacencyList, inDegrees,
} from './adjacency.js';
export { MinHeap } from './min-heap.js';
export { UnionFind } from './union-find.js';
export { normaliseGroups, normaliseEdges } from './groups.js';
