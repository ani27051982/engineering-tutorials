/**
 * Exponential (galloping) search on a sorted array.
 *
 * @module algorithms/searching/exponentialsearch/exponential-search
 *
 * @author Animesh Kumar Dubey
 */
/**
 * Exponential search: double a bound (1, 2, 4, 8, …) while `sorted[bound] < target`,
 * then binary-search the last doubling step.
 *
 * When the doubling stops, every index below `bound / 2` was passed over with a
 * value `< target`, and either `bound >= n` or `sorted[bound] >= target`. So the
 * leftmost copy, if any, is in `[bound / 2, min(bound, n - 1)]`: a lower bound
 * over that half-open range `[bound/2, min(bound, n-1) + 1)` finds it.
 * Starting at `bound = 1` (not 0) is fine because index 0 stays inside the
 * final range when the loop does not run.
 *
 * Its cost depends on the answer's POSITION i, not on n, which makes it the
 * right tool for huge or unbounded sorted sequences when the target is near
 * the front (Timsort's galloping mode uses the same idea).
 *
 * Time O(log i), i = position of the answer. Space O(1).
 * @param {readonly number[]} sorted ascending array (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function exponentialSearch(sorted, target) {
  const n = sorted.length;
  if (n === 0) return -1;
  let bound = 1;
  while (bound < n && sorted[bound] < target) bound *= 2;
  // Lower bound over the half-open range [bound/2, min(bound, n-1) + 1), the same
  // loop as binarysearch's lowerBound but on a sub-range (no slice, so O(1) space).
  let lo = bound >>> 1;
  let hi = Math.min(bound, n - 1) + 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (sorted[mid] < target) lo = mid + 1;
    else hi = mid;
  }
  return lo < n && sorted[lo] === target ? lo : -1;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link exponentialSearch}: a target near the front (found in few doublings),
 * one far away, the leftmost of duplicates, a miss and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/searching/exponentialsearch/exponential-search.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Exponential search ==');
  const sorted = Array.from({ length: 100 }, (_, i) => i * 3); // 0, 3, 6, ..., 297
  // Bounds double 1, 2, 4, 8, ... until they pass the target, then binary search that range.
  run('exponentialSearch(0, 3, ..., 297, 9) (near the front)', () => exponentialSearch(sorted, 9));
  run('exponentialSearch(0, 3, ..., 297, 291) (far away)', () => exponentialSearch(sorted, 291));
  run('exponentialSearch([2, 4, 4, 4, 7], 4) (leftmost)', () => exponentialSearch([2, 4, 4, 4, 7], 4));
  run('exponentialSearch(0, 3, ..., 297, 100) (absent)', () => exponentialSearch(sorted, 100));
  // There is no error path: a miss returns -1.
  run('edge case: empty array', () => exponentialSearch([], 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
