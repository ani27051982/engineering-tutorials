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
 * @param {number} m modulus, integer >= 2
 * @returns {number}
 * @throws {RangeError} if `m < 2` or `gcd(a, m) !== 1` (including `a ≡ 0 mod m`)
 */
export function modInverse(a, m) {
  if (!Number.isInteger(m) || m < 2) throw new RangeError(`modulus must be an integer >= 2, got ${m}`);
  let oldR = ((a % m) + m) % m; // JS % keeps the sign of a; bring it into [0, m)
  let r = m;
  let oldS = 1;
  let s = 0;
  while (r !== 0) {
    const q = Math.floor(oldR / r);
    [oldR, r] = [r, oldR - q * r];
    [oldS, s] = [s, oldS - q * s];
  }
  if (oldR !== 1) throw new RangeError(`${a} has no inverse modulo ${m} (gcd is ${oldR})`);
  return ((oldS % m) + m) % m; // the Bezout coefficient may be negative
}
