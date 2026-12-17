/**
 * Seeded random graph generator for the CORE integration tests. Not a test file.
 *
 * @module tests/helpers/core-random-graph
 *
 * @author Animesh Kumar Dubey
 */
import { randomInt } from './random.js';

/**
 * Random multigraph as plain inputs: `edgeCount` edges `[u, v, w]` with
 * endpoints in `0 .. n-1` (self-loops and parallel edges allowed) and weights
 * in `[minWeight, maxWeight]`.
 * @param {() => number} random seeded generator from `mulberry32`
 * @param {number} n vertex count, >= 1
 * @param {number} edgeCount
 * @param {number} minWeight
 * @param {number} maxWeight
 * @returns {number[][]}
 */
export function coreRandomEdges(random, n, edgeCount, minWeight, maxWeight) {
  return Array.from({ length: edgeCount }, () => [
    randomInt(random, 0, n - 1), randomInt(random, 0, n - 1), randomInt(random, minWeight, maxWeight),
  ]);
}
