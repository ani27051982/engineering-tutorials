/**
 * Interpolation search on a sorted array.
 *
 * @module algorithms/searching/interpolationsearch/interpolation-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Interpolation search: instead of probing the middle, probe where the target
 * SHOULD be if the values grow linearly, like opening a phone book near "S".
 *
 *   pos = lo + floor((target - a[lo]) * (hi - lo) / (a[hi] - a[lo]))
 *
 * Inside the loop `a[lo] <= target <= a[hi]`, so the numerator is >= 0 and
 * `pos` stays in `[lo, hi]`. If `a[lo] === a[hi]` the whole range is one value
 * (equal to the target), so we probe `lo` instead of dividing by zero.
 * After a hit we step LEFT over equal values to return the leftmost copy.
 *
 * The product `(target - a[lo]) * (hi - lo)` can exceed 2^53 for huge values;
 * it is then computed with BigInt so the probe stays exact (typed languages
 * need 64-bit integers here for the same reason).
 *
 * Time O(log log n) expected on uniformly spread values, O(n) worst
 * (e.g. exponentially growing values). Space O(1).
 * @param {readonly number[]} sorted ascending array of integers (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function interpolationSearch(sorted, target) {
  let lo = 0;
  let hi = sorted.length - 1;
  while (lo <= hi && sorted[lo] <= target && target <= sorted[hi]) {
    const pos = sorted[hi] === sorted[lo] ? lo : probe(sorted, lo, hi, target);
    if (sorted[pos] === target) {
      let first = pos;
      while (first > 0 && sorted[first - 1] === target) first -= 1;
      return first;
    }
    if (sorted[pos] < target) lo = pos + 1;
    else hi = pos - 1;
  }
  return -1;
}

/**
 * The interpolation probe, exact even when the intermediate product is not a safe integer.
 * @param {readonly number[]} sorted
 * @param {number} lo
 * @param {number} hi
 * @param {number} target with `sorted[lo] <= target <= sorted[hi]` and `sorted[lo] < sorted[hi]`
 * @returns {number} index in `[lo, hi]`
 */
function probe(sorted, lo, hi, target) {
  const product = (target - sorted[lo]) * (hi - lo);
  if (Number.isSafeInteger(product)) return lo + Math.floor(product / (sorted[hi] - sorted[lo]));
  const exact = (BigInt(target) - BigInt(sorted[lo])) * BigInt(hi - lo) / (BigInt(sorted[hi]) - BigInt(sorted[lo]));
  return lo + Number(exact); // BigInt division truncates, which is floor for non-negative values
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link interpolationSearch}: evenly spread keys (where it shines), the
 * leftmost of duplicates, a miss, all-equal keys and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/searching/interpolationsearch/interpolation-search.js`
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

  console.log('== Interpolation search ==');
  // Uniform keys: the first probe position (target - lo) / (hi - lo) lands right on it.
  const even = [10, 20, 30, 40, 50, 60, 70, 80, 90];
  run(`interpolationSearch(${show(even)}, 70)`, () => interpolationSearch(even, 70));
  const dups = [1, 2, 2, 2, 9, 40, 1000];
  run(`interpolationSearch(${show(dups)}, 2) (leftmost)`, () => interpolationSearch(dups, 2));
  run(`interpolationSearch(${show(dups)}, 41) (absent)`, () => interpolationSearch(dups, 41));
  // All keys equal: the probe formula would divide by zero, so the lesson checks it first.
  run('interpolationSearch([5, 5, 5], 5)', () => interpolationSearch([5, 5, 5], 5));
  // There is no error path: a miss returns -1.
  run('edge case: empty array', () => interpolationSearch([], 5));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
