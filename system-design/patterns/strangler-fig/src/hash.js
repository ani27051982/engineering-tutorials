/**
 * Stable hashing for routing and partitioning. Every decision that must be
 * the same on every facade instance and on every run (which users are in
 * the canary, which CDC partition owns a key, which checksum range holds a
 * key) uses FNV-1a here, never Math.random and never a per-process seed.
 * @module hash
 *
 * @author Animesh Kumar Dubey
 */

/**
 * FNV-1a, 32 bits, over the UTF-16 code units of a string, followed by a
 * murmur3 finaliser so that keys that differ only in their last characters
 * (u1, u2, u3...) still spread over the whole range.
 * @param {string} s
 * @returns {number} 0 .. 2^32 - 1
 */
export function hash32(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/** Buckets in a percentage: 10,000, so 0.01% steps (1% = 100 buckets). */
export const BUCKETS = 10_000;

/**
 * The canary bucket of a user for one route group. The salt is the
 * group's name (and a migration id), fixed for the whole migration: with
 * the same salt, the users in the canary at 1% are a subset of the users at
 * 10%, so nobody flips back to legacy when the percentage grows.
 * @param {string} userId
 * @param {string} salt
 * @returns {number} 0 .. BUCKETS - 1
 */
export function bucketOf(userId, salt) {
  return hash32(`${salt}:${userId}`) % BUCKETS;
}

/**
 * Zipf sampler over n items: rank k (1-based) has weight 1 / k^s.
 * @param {number} n
 * @param {number} s
 * @param {() => number} rand
 * @returns {() => number} index 0..n-1 (0 the most frequent)
 */
export function zipf(n, s, rand) {
  const cdf = new Float64Array(n);
  let total = 0;
  for (let k = 1; k <= n; k++) {
    total += 1 / k ** s;
    cdf[k - 1] = total;
  }
  return () => {
    const u = rand() * total;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  };
}

/** Rounds to two decimals (report numbers). */
export const r2 = (x) => Math.round(x * 100) / 100;
