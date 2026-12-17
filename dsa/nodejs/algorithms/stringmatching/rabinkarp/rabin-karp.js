/**
 * Rabin-Karp string matching with a rolling polynomial hash.
 *
 * @module algorithms/stringmatching/rabinkarp/rabin-karp
 *
 * @author Animesh Kumar Dubey
 */

/** Hash base: one digit per possible byte value. */
export const RABIN_KARP_BASE = 256;
/**
 * Prime modulus. `h * 256 + 255` and `127 * p` both stay far below 2^53, so every intermediate
 * value is an exact JavaScript number (no BigInt needed).
 */
export const RABIN_KARP_MOD = 1_000_000_007;

/**
 * Polynomial hash in Horner form: `h = (h * 256 + code(ch)) mod 1_000_000_007`, starting from 0
 * (so `""` hashes to 0). Fixed so every language computes the same values.
 * Time O(length), space O(1).
 * @param {string} s ASCII
 * @returns {number} in `[0, RABIN_KARP_MOD)`
 */
export function rabinKarpHash(s) {
  let h = 0;
  for (let i = 0; i < s.length; i += 1) h = (h * RABIN_KARP_BASE + s.charCodeAt(i)) % RABIN_KARP_MOD;
  return h;
}

/**
 * Every start index (ascending) where `pattern` occurs in `text`, overlapping matches included.
 *
 * Compare the pattern's hash with the hash of each length-`m` window of the text. The window hash
 * is ROLLED in O(1): remove the leaving character's contribution `code(out) * 256^(m-1)`, shift by
 * multiplying by 256, add the entering character. JavaScript's `%` keeps the sign of the dividend,
 * so the subtraction is normalised back into `[0, p)` by adding `p`.
 *
 * Equal hashes do NOT prove equal strings (different strings can collide), so every hash hit is
 * only a candidate and is verified character by character before it is reported.
 *
 * Time O(n + m) expected, O(n·m) worst case (many collisions or many matches); space O(1).
 * @param {string} text ASCII
 * @param {string} pattern ASCII, non-empty
 * @returns {number[]}
 * @throws {RangeError} if `pattern` is empty
 */
export function rabinKarpSearch(text, pattern) {
  if (pattern.length === 0) throw new RangeError('pattern must not be empty');
  const n = text.length;
  const m = pattern.length;
  if (m > n) return [];
  let high = 1; // 256^(m-1) mod p: the weight of the window's first character
  for (let i = 1; i < m; i += 1) high = (high * RABIN_KARP_BASE) % RABIN_KARP_MOD;
  const patternHash = rabinKarpHash(pattern);
  let windowHash = rabinKarpHash(text.slice(0, m));
  /** @type {number[]} */
  const out = [];
  for (let i = 0; i + m <= n; i += 1) {
    if (windowHash === patternHash && text.startsWith(pattern, i)) out.push(i); // verify the candidate
    if (i + m < n) {
      const without = (windowHash - ((text.charCodeAt(i) * high) % RABIN_KARP_MOD) + RABIN_KARP_MOD) % RABIN_KARP_MOD;
      windowHash = (without * RABIN_KARP_BASE + text.charCodeAt(i + m)) % RABIN_KARP_MOD;
    }
  }
  return out;
}
