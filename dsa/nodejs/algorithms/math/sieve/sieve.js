/**
 * Sieve of Eratosthenes: all primes up to n.
 *
 * @module algorithms/math/sieve/sieve
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Every prime `<= n`, ascending. `n < 2` (negatives included) gives `[]`, without allocating.
 *
 * Mark every number as a prime candidate, then for each prime `p` with `p * p <= n` cross out its
 * multiples starting at `p * p`: smaller multiples `k * p` (k < p) were already crossed out by the
 * prime factors of `k`. Whatever is never crossed out is prime.
 *
 * Time O(n log log n), space O(n) (one byte per number with a `Uint8Array`).
 * @param {number} n inclusive upper bound
 * @returns {number[]}
 */
export function sieve(n) {
  if (n < 2) return [];
  const composite = new Uint8Array(n + 1); // 0 = still a candidate; indices 0 and 1 are skipped below
  for (let p = 2; p * p <= n; p += 1) {
    if (composite[p]) continue;
    for (let q = p * p; q <= n; q += p) composite[q] = 1;
  }
  /** @type {number[]} */
  const primes = [];
  for (let i = 2; i <= n; i += 1) if (!composite[i]) primes.push(i); // `<= n`: n itself may be prime
  return primes;
}
