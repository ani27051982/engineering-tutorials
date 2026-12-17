/**
 * Stable bucketing with FNV-1a (32 bit), shared by the canary and
 * feature-flag lessons.
 *
 * A user must land in the same bucket on every request, on every server and
 * in every language, or they would flip between versions. JavaScript has no
 * built-in string hash, and an ad-hoc one would differ from the other
 * languages; FNV-1a is tiny and specified to the bit:
 *
 *     h = 2166136261
 *     for each UTF-8 byte b:  h = ((h XOR b) * 16777619) mod 2^32
 *
 * and `stableBucket(key) = fnv1a32(key) % 100` gives a bucket in 0..99.
 *
 * @module microservices/canary/stable-hash
 *
 * @author Animesh Kumar Dubey
 */

/** FNV-1a 32-bit offset basis. */
export const FNV_OFFSET_BASIS = 2166136261;
/** FNV-1a 32-bit prime. */
export const FNV_PRIME = 16777619;

const encoder = new TextEncoder();

/**
 * FNV-1a 32-bit hash of the UTF-8 bytes of `text`.
 * @param {string} text
 * @returns {number} an unsigned integer in 0 .. 2^32 - 1
 */
export function fnv1a32(text) {
  let h = FNV_OFFSET_BASIS;
  // Bytes, not UTF-16 code units: "ë" is two bytes and must be hashed as two.
  for (const byte of encoder.encode(text)) {
    // `h * FNV_PRIME` as a double would lose bits past 2^53; Math.imul
    // multiplies mod 2^32 exactly, and `>>> 0` turns its signed result unsigned.
    h = Math.imul(h ^ byte, FNV_PRIME) >>> 0;
  }
  return h;
}

/**
 * Bucket 0..99 of `key`; the same key always gives the same bucket.
 * @param {string} key
 * @returns {number}
 */
export function stableBucket(key) {
  return fnv1a32(key) % 100;
}
