/**
 * Count the 1 bits of an integer with Brian Kernighan's trick.
 *
 * @module algorithms/bitmanipulation/countsetbits/count-set-bits
 *
 * @author Animesh Kumar Dubey
 */

/** Exclusive upper bound of the accepted range: JavaScript bitwise operators work on 32-bit signed integers. */
const LIMIT = 2 ** 31;

/**
 * Number of set bits (the population count) of `n`.
 *
 * `n & (n - 1)` clears the LOWEST set bit: subtracting 1 flips that bit to 0 and every 0 below it
 * to 1, and the AND keeps only the bits above. So the loop runs once per set bit, not once per bit.
 *
 * The range is checked first: JavaScript's `&` converts to a 32-bit signed integer, so 2^31 and
 * beyond would silently wrap, and a negative input (two's complement, a run of leading ones) is
 * outside the lesson's contract.
 *
 * Time O(number of set bits) <= O(31), space O(1).
 * @param {number} n integer with `0 <= n < 2^31`
 * @returns {number}
 * @throws {RangeError} if `n` is not an integer in `[0, 2^31)`
 */
export function countSetBits(n) {
  if (!Number.isInteger(n) || n < 0 || n >= LIMIT) throw new RangeError(`n must be an integer in [0, 2^31), got ${n}`);
  let count = 0;
  let rest = n;
  while (rest !== 0) {
    rest &= rest - 1; // drop the lowest set bit
    count += 1;
  }
  return count;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link countSetBits}: a few numbers with their binary form, zero, the
 * largest allowed value and the error outside `[0, 2^31)`.
 *
 * Run from `dsa/nodejs`: `node algorithms/bitmanipulation/countsetbits/count-set-bits.js`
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

  console.log('== Count set bits (Kernighan) ==');
  // Each loop step clears the lowest set bit with n & (n - 1): 12 (1100) takes two steps.
  for (const n of [12, 7, 255, 1024]) {
    run(`countSetBits(${n}) [${n.toString(2)}]`, () => countSetBits(n));
  }
  run('edge case: countSetBits(0)', () => countSetBits(0));
  run('countSetBits(2^31 - 1) (largest allowed)', () => countSetBits(2 ** 31 - 1));
  // 2^31 would wrap to a negative number under JavaScript's 32-bit &, so it is rejected.
  run('error: countSetBits(2^31)', () => countSetBits(2 ** 31));
  run('error: countSetBits(-1)', () => countSetBits(-1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
