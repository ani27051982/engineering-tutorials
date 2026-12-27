/**
 * Greatest common divisor (Euclid) and least common multiple.
 *
 * @module algorithms/math/gcdlcm/gcd-lcm
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Greatest common divisor by Euclid's algorithm: `gcd(a, b) = gcd(b, a mod b)`, `gcd(a, 0) = a`.
 * Works on absolute values, so the result is never negative (JavaScript's `%` keeps the sign of
 * the dividend). `gcd(0, 0) = 0` by convention.
 *
 * Each two steps at least halve the larger value, so the loop is logarithmic.
 * Time O(log min(|a|, |b|)), space O(1).
 * @param {number} a integer (|a| <= 2^53)
 * @param {number} b integer
 * @returns {number} >= 0
 */
export function gcd(a, b) {
  let x = Math.abs(a);
  let y = Math.abs(b);
  while (y !== 0) [x, y] = [y, x % y];
  return x;
}

/**
 * Least common multiple: `|a| / gcd(a, b) * |b|`, dividing FIRST so the intermediate value never
 * exceeds the result (`a * b` first could pass 2^53, or 2^31 in 32-bit languages).
 * `lcm(a, 0) = 0` (and `lcm(0, 0) = 0`, avoiding a division by zero).
 * Exact while the result is at most 2^53 - 1; a larger one is rounded (use `BigInt` there).
 * Time O(log min(|a|, |b|)), space O(1).
 * @param {number} a integer
 * @param {number} b integer
 * @returns {number} >= 0
 */
export function lcm(a, b) {
  if (a === 0 || b === 0) return 0;
  return (Math.abs(a) / gcd(a, b)) * Math.abs(b);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link gcd} and {@link lcm}: Euclid on a classic pair, coprime numbers,
 * negatives, zeros and the "divide first" lcm.
 *
 * Run from `dsa/nodejs`: `node algorithms/math/gcdlcm/gcd-lcm.js`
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

  console.log('== GCD and LCM ==');
  // gcd(48, 18) = gcd(18, 12) = gcd(12, 6) = gcd(6, 0) = 6.
  run('gcd(48, 18)', () => gcd(48, 18));
  run('lcm(4, 6)', () => lcm(4, 6));
  run('gcd(17, 5) (coprime)', () => gcd(17, 5));
  run('gcd(-12, 18) (never negative)', () => gcd(-12, 18));
  run('edge case: gcd(0, 0), lcm(7, 0)', () => [gcd(0, 0), lcm(7, 0)]);
  // Dividing by the gcd before multiplying keeps the intermediate value small.
  run('lcm(2^30, 2^30 * 3)', () => lcm(2 ** 30, 2 ** 30 * 3));
  // There is no error path: every pair of integers has a gcd and an lcm.
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
