/**
 * Modular inverse by the extended Euclidean algorithm.
 *
 * @module algorithms/math/modularinverse/modular-inverse
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The `x` in `[1, m)` with `a * x ≡ 1 (mod m)`.
 *
 * Extended Euclid on `(a mod m, m)` keeps the invariant `old_r ≡ old_s · a (mod m)` (and
 * `r ≡ s · a`) while running Euclid's remainder sequence. It ends with `old_r = gcd(a, m)`; when
 * that is 1, `old_s · a ≡ 1`, so `old_s` (normalised into `[0, m)`) is the inverse. When the gcd is
 * not 1 no inverse exists. A negative `a` is reduced into `[0, m)` first.
 *
 * Time O(log m), space O(1).
 * @param {number} a integer (may be negative)
 * @param {number} m modulus, integer from 2 to 2^53 - 1
 * @returns {number}
 * @throws {RangeError} if `m` is not an integer in that range or `gcd(a, m) !== 1` (including `a ≡ 0 mod m`)
 */
export function modInverse(a, m) {
  if (!Number.isSafeInteger(m) || m < 2) throw new RangeError(`modulus must be an integer from 2 to 2^53 - 1, got ${m}`);
  let oldR = floorMod(a, m);
  let r = m;
  let oldS = 1;
  let s = 0;
  while (r !== 0) {
    const q = Math.floor(oldR / r);
    [oldR, r] = [r, oldR - q * r];
    [oldS, s] = [s, oldS - q * s];
  }
  if (oldR !== 1) throw new RangeError(`${a} has no inverse modulo ${m} (gcd is ${oldR})`);
  return floorMod(oldS, m); // the Bezout coefficient may be negative
}

/**
 * `x mod m` in `[0, m)`; JS `%` keeps the sign of `x`. `m` is added only to a negative remainder:
 * the shorter `((x % m) + m) % m` adds two numbers of up to 2^53 and rounds for a large `m`.
 * @param {number} x
 * @param {number} m
 * @returns {number}
 */
function floorMod(x, m) {
  const r = x % m;
  return r < 0 ? r + m : r;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link modInverse}: an inverse checked by multiplication, a negative input,
 * and the errors when no inverse exists or the modulus is too small.
 *
 * Run from `dsa/nodejs`: `node algorithms/math/modularinverse/modular-inverse.js`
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

  console.log('== Modular inverse (extended Euclid) ==');
  const x = modInverse(3, 11);
  // Check: 3 * 4 = 12 = 1 (mod 11).
  console.log(`modInverse(3, 11) -> ${x} (check: 3 * ${x} mod 11 = ${(3 * x) % 11})`);
  run('modInverse(10, 17)', () => modInverse(10, 17));
  run('modInverse(-3, 11) (reduced to 8 first)', () => modInverse(-3, 11));
  run('edge case: modInverse(1, 2)', () => modInverse(1, 2));
  run('error: modInverse(6, 9) (gcd is 3)', () => modInverse(6, 9));
  run('error: modInverse(3, 1) (modulus < 2)', () => modInverse(3, 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
