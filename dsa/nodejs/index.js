/**
 * Entry point of the Node.js DSA tutorials: everything in one import.
 *
 * Never needs editing when a lesson is added: it re-exports the two area
 * barrels, which in turn list every topic and category up front.
 *
 * @example
 * import { DynamicArray, mergeSort, bfs } from './index.js';
 *
 * @module tutorials-dsa-nodejs
 *
 * @author Animesh Kumar Dubey
 */
export * from './datastructures/index.js';
export * from './algorithms/index.js';
