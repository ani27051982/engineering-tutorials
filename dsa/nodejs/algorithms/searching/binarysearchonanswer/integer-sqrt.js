/**
 * Binary search on the answer, worked example: integer square root.
 *
 * @module algorithms/searching/binarysearchonanswer/integer-sqrt
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest k whose square is still a safe integer: floor(sqrt(2^53 - 1)).
 * Capping the search range here keeps every `mid * mid` exact.
 */
const MAX_SAFE_ROOT = 94906265;

/**
 * Floor of the square root of a non-negative integer, by "binary search on the
 * answer": the predicate `k * k <= n` is true for small k and false for large k,
 * and we look for the last k where it holds.
 * Time O(log n), space O(1).
 * @param {number} n non-negative safe integer
 * @returns {number} largest k with k*k <= n
 * @throws {RangeError} if `n` is negative or not a safe integer
 */
export function integerSqrt(n) {
  if (!Number.isSafeInteger(n) || n < 0) throw new RangeError(`integerSqrt needs a non-negative safe integer, got ${n}`);
  // Search the first k in [0, hi) with k*k > n; the answer is k - 1.
  // hi = min(n, MAX_SAFE_ROOT + 1) + 1 keeps every mid*mid below 2^54, where it is
  // still an exact (even) integer.
  let lo = 0;
  let hi = Math.min(n, MAX_SAFE_ROOT + 1) + 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (mid * mid <= n) lo = mid + 1;
    else hi = mid;
  }
  return lo - 1;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of the three "binary search on the answer" lessons in this folder:
 * {@link integerSqrt}, `shipWithinDays` and `minEatingSpeed`, with an edge case and an error
 * for each.
 *
 * Run from `dsa/nodejs`: `node algorithms/searching/binarysearchonanswer/integer-sqrt.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing this module never loads the sibling lessons.
  const { shipWithinDays } = await import('./ship-within-days.js');
  const { minEatingSpeed } = await import('./min-eating-speed.js');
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

  console.log('== Binary search on the answer ==');
  // Predicate k * k <= n flips once from true to false: we want the last true.
  run('integerSqrt(17)', () => integerSqrt(17));
  run('integerSqrt(144) (perfect square)', () => integerSqrt(144));
  run('integerSqrt(Number.MAX_SAFE_INTEGER) (no float rounding)', () => integerSqrt(Number.MAX_SAFE_INTEGER));
  run('edge case: integerSqrt(0)', () => integerSqrt(0));
  run('error: integerSqrt(-4)', () => integerSqrt(-4));

  // Answer range [max weight, total weight]; predicate "ships within `days`" (first true).
  const weights = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
  run(`shipWithinDays(${show(weights)}, 5)`, () => shipWithinDays(weights, 5));
  run('edge case: shipWithinDays(same, 1) (one day: total weight)', () => shipWithinDays(weights, 1));
  run('error: shipWithinDays(same, 0)', () => shipWithinDays(weights, 0));

  // Answer range [1, max pile]; predicate "Koko finishes within h hours" (first true).
  const piles = [3, 6, 7, 11];
  run(`minEatingSpeed(${show(piles)}, 8)`, () => minEatingSpeed(piles, 8));
  run('edge case: minEatingSpeed(same, 4) (one hour per pile: max pile)', () => minEatingSpeed(piles, 4));
  run('error: minEatingSpeed(same, 3) (fewer hours than piles)', () => minEatingSpeed(piles, 3));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
