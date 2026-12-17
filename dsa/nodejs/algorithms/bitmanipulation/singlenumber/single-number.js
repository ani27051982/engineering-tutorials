/**
 * Single number: the one value that appears once when every other value appears twice, via XOR.
 *
 * @module algorithms/bitmanipulation/singlenumber/single-number
 *
 * @author Animesh Kumar Dubey
 */

/**
 * XOR of all values. Since `x ^ x = 0`, `x ^ 0 = x` and XOR is commutative and associative, every
 * pair cancels and only the lonely value survives, whatever the order.
 *
 * Precondition (not validated): every value appears exactly twice except one. On other inputs the
 * result is simply the XOR of everything. Negative 32-bit integers are fine.
 *
 * Time O(n), space O(1).
 * @param {readonly number[]} nums 32-bit integers
 * @returns {number}
 * @throws {RangeError} on an empty array (there is no single number)
 */
export function singleNumber(nums) {
  if (nums.length === 0) throw new RangeError('nums must not be empty');
  let acc = 0; // the XOR identity; starting at nums[0] would XOR it in twice
  for (const x of nums) acc ^= x;
  return acc;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link singleNumber}: pairs cancelling under XOR, negatives, a single
 * element and the error for an empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/bitmanipulation/singlenumber/single-number.js`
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

  console.log('== Single number (XOR) ==');
  // 4 ^ 1 ^ 2 ^ 1 ^ 2: the pairs cancel (x ^ x = 0) whatever their order, leaving 4.
  run('singleNumber([4, 1, 2, 1, 2])', () => singleNumber([4, 1, 2, 1, 2]));
  run('singleNumber([-3, 7, 7]) (negatives are fine)', () => singleNumber([-3, 7, 7]));
  run('edge case: singleNumber([9])', () => singleNumber([9]));
  run('error: singleNumber([])', () => singleNumber([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
