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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link sieve}: primes up to 30 and 100, the small edge cases and a negative
 * bound.
 *
 * Run from `dsa/nodejs`: `node algorithms/math/sieve/sieve.js`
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

  console.log('== Sieve of Eratosthenes ==');
  run('sieve(30)', () => sieve(30));
  run('sieve(100).length (25 primes below 100)', () => sieve(100).length);
  run('sieve(2) (smallest prime)', () => sieve(2));
  run('edge case: sieve(1)', () => sieve(1));
  // There is no error path: any bound below 2, negatives included, gives [].
  run('edge case: sieve(-10)', () => sieve(-10));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
