/**
 * Pieces shared by both hash tables: the bucket function and the sizing policy.
 *
 * Keys are integers and the "hash" is the identity, so the bucket of a key is
 * simply `key mod capacity`. That keeps collisions predictable for teaching
 * (1, 9, 17 and -7 all land in bucket 1 of an 8-slot table). Real tables mix
 * the bits of the hash first so that patterned keys (multiples of 8, say) do
 * not all collide.
 *
 * @module datastructures/hashtable/hash-bucket
 *
 * @author Animesh Kumar Dubey
 */

/** Capacity (number of buckets or slots) of a brand-new hash table. */
export const INITIAL_HASH_TABLE_CAPACITY = 8;

/**
 * Bucket of `key` in a table of `capacity` buckets, using FLOORED modulo so the
 * result is always in `[0, capacity)`. JavaScript's `%` keeps the sign of the
 * dividend (`-1 % 8 === -1`), which would index a bucket that does not exist;
 * adding `capacity` first fixes that (`hashBucketIndex(-1, 8) === 7`). O(1).
 *
 * @param {number} key integer key
 * @param {number} capacity positive integer
 * @returns {number} bucket index in `[0, capacity)`
 */
export function hashBucketIndex(key, capacity) {
  return ((key % capacity) + capacity) % capacity;
}

/**
 * Maximum load factor 3/4, compared in integers (no floating point): a table
 * holding `occupied` entries is over the limit when `4 * occupied > 3 * capacity`.
 *
 * @param {number} occupied entries (and, for probing, tombstones) after the insert
 * @param {number} capacity
 * @returns {boolean}
 */
export function exceedsMaxLoad(occupied, capacity) {
  return 4 * occupied > 3 * capacity;
}

/**
 * Throws unless `key` is a safe integer: the bucket function above only works
 * for integers (`1.5 % 8` is not a bucket).
 * @param {unknown} key
 * @returns {asserts key is number}
 * @throws {RangeError}
 */
export function checkIntegerKey(key) {
  if (!Number.isSafeInteger(key)) throw new RangeError(`hash table keys must be integers, got ${String(key)}`);
}
