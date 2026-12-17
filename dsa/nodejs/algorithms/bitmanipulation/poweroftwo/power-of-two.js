/**
 * Power-of-two test with a single bit trick.
 *
 * @module algorithms/bitmanipulation/poweroftwo/power-of-two
 *
 * @author Animesh Kumar Dubey
 */

/**
 * True when `n` is a power of two (1, 2, 4, 8, ...): it is positive and has exactly one set bit.
 * Clearing the lowest set bit with `n & (n - 1)` leaves 0 exactly in that case.
 *
 * `n > 0` is checked first: 0 also satisfies `n & (n - 1) === 0`, and negative numbers are never
 * powers of two (−2^31 even has a single set bit in two's complement). The parentheses matter:
 * `n & n - 1 === 0` parses as `n & ((n - 1) === 0)` in JavaScript.
 *
 * Time O(1), space O(1).
 * @param {number} n integer in `[-2^31, 2^31 - 1]`
 * @returns {boolean}
 */
export function isPowerOfTwo(n) {
  return n > 0 && (n & (n - 1)) === 0;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link isPowerOfTwo}: powers and non-powers, zero, a negative number and the
 * 32-bit extremes.
 *
 * Run from `dsa/nodejs`: `node algorithms/bitmanipulation/poweroftwo/power-of-two.js`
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

  console.log('== Power of two ==');
  // A power of two has exactly one set bit, so n & (n - 1) clears it to 0.
  for (const n of [1, 2, 16, 1024, 6, 12]) {
    run(`isPowerOfTwo(${n}) [${n.toString(2)}]`, () => isPowerOfTwo(n));
  }
  // 0 also gives 0 & -1 === 0, which is why n > 0 is checked first.
  run('edge case: isPowerOfTwo(0)', () => isPowerOfTwo(0));
  run('isPowerOfTwo(-8) (negatives never are)', () => isPowerOfTwo(-8));
  run('isPowerOfTwo(-(2^31)) (one set bit in two\'s complement, still no)', () => isPowerOfTwo(-(2 ** 31)));
  // There is no error path: the function answers false for anything that is not a power of two.
  run('isPowerOfTwo(2^30) (largest 32-bit power)', () => isPowerOfTwo(2 ** 30));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
