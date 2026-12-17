/**
 * Comparator contract shared by every comparison sort in this category.
 *
 * A comparator follows the `Array.prototype.sort` contract: negative if
 * `a < b`, zero if equal, positive if `a > b`. The default compares numbers
 * numerically; JavaScript's built-in `sort()` without a comparator compares as
 * STRINGS (`[10, 9].sort()` gives `[10, 9]`), a classic trap.
 *
 * Not a lesson by itself: every sorting lesson imports `ascending` from here so
 * that all sorts share one default order.
 *
 * @module algorithms/sorting/comparators
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @template T
 * @callback Comparator
 * @param {T} a
 * @param {T} b
 * @returns {number} negative if a < b, 0 if equal, positive if a > b
 */

/**
 * Numeric ascending order.
 * @param {number} a
 * @param {number} b
 * @returns {number}
 */
export const ascending = (a, b) => a - b;
