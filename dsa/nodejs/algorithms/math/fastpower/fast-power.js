/**
 * Fast modular exponentiation by repeated squaring.
 *
 * @module algorithms/math/fastpower/fast-power
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest modulus accepted: `(FAST_POWER_MAX_MOD - 1)^2 < 2^53`, so every product of two residues
 * is an exact JavaScript number (no BigInt needed).
 */
export const FAST_POWER_MAX_MOD = 94_906_265;

/**
 * `base^exp mod mod`, in `[0, mod)`, by square-and-multiply.
 *
 * Read `exp` in binary from the lowest bit: `b` runs through `base^1, base^2, base^4, ...`
 * (square each step) and is multiplied into the result whenever the current bit is 1. Reducing
 * mod `mod` after every product keeps the numbers small.
 * A negative base is normalised into `[0, mod)` first (`%` in JS can be negative).
 * `exp = 0` gives `1 % mod`: 1, or 0 when `mod = 1` (everything is 0 mod 1), so `0^0 = 1`.
 *
 * Time O(log exp) multiplications, space O(1).
 * @param {number} base integer, `|base| < 2^31`
 * @param {number} exp integer, `0 <= exp < 2^31`
 * @param {number} mod integer, `1 <= mod <= 94_906_265`
 * @returns {number}
 * @throws {RangeError} if `exp < 0`, `mod < 1` or `mod > FAST_POWER_MAX_MOD` (or a non-integer)
 */
export function fastPower(base, exp, mod) {
  if (!Number.isInteger(exp) || exp < 0) throw new RangeError(`exp must be a non-negative integer, got ${exp}`);
  if (!Number.isInteger(mod) || mod < 1 || mod > FAST_POWER_MAX_MOD) {
    throw new RangeError(`mod must be an integer in [1, ${FAST_POWER_MAX_MOD}], got ${mod}`);
  }
  let result = 1 % mod;
  let b = ((base % mod) + mod) % mod; // normalise a negative base into [0, mod)
  let e = exp;
  while (e > 0) {
    if (e % 2 === 1) result = (result * b) % mod;
    b = (b * b) % mod;
    e = Math.floor(e / 2);
  }
  return result;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link fastPower}: square-and-multiply on small and huge exponents, a
 * negative base, `x^0` and the errors for a bad exponent or modulus.
 *
 * Run from `dsa/nodejs`: `node algorithms/math/fastpower/fast-power.js`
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

  console.log('== Fast modular exponentiation ==');
  // 13 = 1101 in binary: 3^13 = 3^8 * 3^4 * 3^1, three multiplies instead of twelve.
  run('fastPower(3, 13, 1000)', () => fastPower(3, 13, 1000));
  run('fastPower(2, 1_000_000_000, 1_000_007) (30 squarings)', () => fastPower(2, 1_000_000_000, 1_000_007));
  run('fastPower(-2, 3, 5) (negative base normalised)', () => fastPower(-2, 3, 5));
  run('edge case: fastPower(0, 0, 7) (0^0 = 1)', () => fastPower(0, 0, 7));
  run('edge case: fastPower(5, 3, 1) (everything is 0 mod 1)', () => fastPower(5, 3, 1));
  run('error: fastPower(2, -1, 7)', () => fastPower(2, -1, 7));
  run(`error: mod above FAST_POWER_MAX_MOD (${FAST_POWER_MAX_MOD})`, () => fastPower(2, 3, FAST_POWER_MAX_MOD + 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
