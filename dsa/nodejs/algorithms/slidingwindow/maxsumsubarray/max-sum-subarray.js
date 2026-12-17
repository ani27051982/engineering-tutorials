/**
 * Maximum sum of a window of exactly k consecutive elements (fixed-size sliding window).
 *
 * @module algorithms/slidingwindow/maxsumsubarray/max-sum-subarray
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest sum over all windows of exactly `k` consecutive elements. Negative values are fine.
 *
 * Sum the first window once; then slide one step at a time: add the entering element
 * `nums[i]` and subtract the leaving one `nums[i - k]`. Invariant: after step `i`, `window`
 * is the sum of `nums[i-k+1..i]`. `best` starts at the first window's sum (not 0), so an
 * all-negative array still gets a negative answer.
 *
 * Time O(n), space O(1).
 * @param {readonly number[]} nums
 * @param {number} k window size, `1 <= k <= nums.length`
 * @returns {number}
 * @throws {RangeError} if `k` is not an integer in `[1, nums.length]` (so `[]` always throws)
 */
export function maxSumSubarray(nums, k) {
  if (!Number.isInteger(k) || k < 1 || k > nums.length) {
    throw new RangeError(`k must be an integer in [1, ${nums.length}], got ${k}`);
  }
  let window = 0;
  for (let i = 0; i < k; i += 1) window += nums[i];
  let best = window;
  for (let i = k; i < nums.length; i += 1) { // `<` length: the last window ends at n - 1
    window += nums[i] - nums[i - k];
    if (window > best) best = window;
  }
  return best;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link maxSumSubarray}: a fixed window sliding over a small array, negative
 * numbers, a window as wide as the array and the error for a bad window size.
 *
 * Run from `dsa/nodejs`: `node algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js`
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

  console.log('== Maximum sum subarray of size k ==');
  const nums = [2, 1, 5, 1, 3, 2];
  // Slide: add the element entering on the right, subtract the one leaving on the left.
  run(`maxSumSubarray(${show(nums)}, 3)`, () => maxSumSubarray(nums, 3));
  run('maxSumSubarray([-3, -1, -7, -2], 2) (all negative)', () => maxSumSubarray([-3, -1, -7, -2], 2));
  run(`edge case: k = length (one window), k = 6`, () => maxSumSubarray(nums, 6));
  run(`error: k = 7 on 6 numbers`, () => maxSumSubarray(nums, 7));
  run('error: empty array', () => maxSumSubarray([], 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
