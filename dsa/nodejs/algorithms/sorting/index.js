/**
 * Sorting category barrel: re-exports every sorting lesson.
 * A new sorting lesson adds ONE line here (and nothing anywhere else).
 * @module algorithms/sorting
 */
export { ascending } from './comparators.js';
export * from './insertionsort/index.js';
export * from './mergesort/index.js';
export * from './quicksort/index.js';
export * from './heapsort/index.js';
export * from './countingsort/index.js';
