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
 * Time O(log min(|a|, |b|)), space O(1).
 * @param {number} a integer
 * @param {number} b integer
 * @returns {number} >= 0
 */
export function lcm(a, b) {
  if (a === 0 || b === 0) return 0;
  return (Math.abs(a) / gcd(a, b)) * Math.abs(b);
}
