/**
 * Data structures barrel: re-exports every topic's own `index.js`.
 *
 * All 15 topics are listed already (unbuilt ones export nothing yet), so adding
 * a data structure never touches this file: a lesson only edits its own
 * topic's `index.js`.
 *
 * @module datastructures
 *
 * @author Animesh Kumar Dubey
 */
export { EmptyCollectionError } from './errors.js';
export * from './array/index.js';
export * from './linkedlist/index.js';
export * from './stack/index.js';
export * from './queue/index.js';
export * from './binarysearchtree/index.js';
export * from './hashtable/index.js';
export * from './heap/index.js';
export * from './binarytree/index.js';
export * from './balancedtree/index.js';
export * from './trie/index.js';
export * from './graph/index.js';
export * from './disjointset/index.js';
export * from './rangequery/index.js';
export * from './string/index.js';
export * from './matrix/index.js';
