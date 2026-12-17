/**
 * Test helper owned by the CORE algorithm lessons (sorting, searching, graph
 * traversal, shortest paths, MST, graph ordering). Not a test file itself.
 *
 * @module tests/helpers/core-outcome
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Runs `fn` and returns its result, or the fixture value `"error"` when it
 * throws a `RangeError` (the error every CORE lesson throws for invalid input;
 * `NegativeCycleError` is a subclass). Any other exception is a real bug and
 * is re-thrown, so a `TypeError` can never pass as an expected error.
 * @template T
 * @param {() => T} fn
 * @returns {T | 'error'}
 */
export function coreOutcome(fn) {
  try {
    return fn();
  } catch (error) {
    if (error instanceof RangeError) return 'error';
    throw error;
  }
}

/**
 * Fixture name → JavaScript export name: `tim_sort` → `timSort`.
 * @param {string} snake
 * @returns {string}
 */
export function coreCamelName(snake) {
  return snake.replace(/_([a-z])/g, (_, letter) => letter.toUpperCase());
}

/**
 * Whether `edges` (undirected `[u, v, w]`) form a forest on `n` vertices,
 * checked with a tiny independent union-find (so tests do not trust the code under test).
 * @param {number} n
 * @param {ReadonlyArray<readonly number[]>} edges
 * @returns {boolean}
 */
export function coreIsForest(n, edges) {
  const parent = Array.from({ length: n }, (_, i) => i);
  /** @param {number} x @returns {number} */
  const find = (x) => (parent[x] === x ? x : (parent[x] = find(parent[x])));
  for (const [u, v] of edges) {
    const ru = find(u);
    const rv = find(v);
    if (ru === rv) return false;
    parent[ru] = rv;
  }
  return true;
}
