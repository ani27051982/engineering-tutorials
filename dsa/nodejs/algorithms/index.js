/**
 * Algorithms barrel: re-exports every category's own `index.js`.
 *
 * All 15 categories are listed already, so adding a lesson never touches this
 * file: a lesson only edits its own category's `index.js`.
 * `graphutil/` is support code and is intentionally not re-exported.
 *
 * @module algorithms
 *
 * @author Animesh Kumar Dubey
 */
export * from './sorting/index.js';
export * from './searching/index.js';
export * from './graphtraversal/index.js';
export * from './shortestpath/index.js';
export * from './minimumspanningtree/index.js';
export * from './graphordering/index.js';
export * from './dynamicprogramming/index.js';
export * from './greedy/index.js';
export * from './backtracking/index.js';
export * from './divideandconquer/index.js';
export * from './twopointers/index.js';
export * from './slidingwindow/index.js';
export * from './stringmatching/index.js';
export * from './bitmanipulation/index.js';
export * from './math/index.js';
