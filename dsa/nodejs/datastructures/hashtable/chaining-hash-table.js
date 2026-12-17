/**
 * Hash table with SEPARATE CHAINING: every bucket holds a small list (a
 * "chain") of the entries whose keys hash to it. A collision just makes a chain
 * longer.
 *
 * Sizing: capacity starts at 8 and doubles when inserting a NEW key would push
 * the load factor `size / capacity` above 3/4. Doubling re-buckets every entry
 * (its bucket depends on the capacity), which costs O(n) but happens so rarely
 * that `put` is still amortized O(1). Updating an existing key never resizes.
 *
 * Invariants:
 * - every entry `[k, v]` sits in chain `hashBucketIndex(k, capacity)`
 * - keys are unique across all chains; `size` counts the entries
 * - `4 * size <= 3 * capacity` after every operation
 *
 * @module datastructures/hashtable/chaining-hash-table
 *
 * @author Animesh Kumar Dubey
 */
import { INITIAL_HASH_TABLE_CAPACITY, checkIntegerKey, exceedsMaxLoad, hashBucketIndex } from './hash-bucket.js';

/**
 * Integer-keyed hash table with separate chaining.
 *
 * | operation                          | expected | worst case |
 * |------------------------------------|----------|------------|
 * | put / get / contains / remove      | O(1)     | O(n) (all keys in one chain) |
 * | resize (inside put)                | O(n), amortized O(1) | |
 * | size / isEmpty / capacity          | O(1)     |            |
 * | keys / items                       | O(n log n) (sorted output) | |
 *
 * @template V
 */
export class ChainingHashTable {
  /** @type {Array<Array<[number, V]>>} one chain per bucket */
  #buckets = ChainingHashTable.#emptyBuckets(INITIAL_HASH_TABLE_CAPACITY);
  #size = 0;

  /**
   * Stores `value` under `key`. An existing key is updated in place; a new key
   * may first trigger a resize, then goes to the END of its chain.
   * O(1) expected.
   * @param {number} key integer
   * @param {V} value
   * @returns {boolean} true if `key` was new, false if its value was replaced
   * @throws {RangeError} if `key` is not an integer
   */
  put(key, value) {
    checkIntegerKey(key);
    const existing = this.#entry(key);
    if (existing !== undefined) {
      existing[1] = value; // update: size unchanged, so never a reason to grow
      return false;
    }
    if (exceedsMaxLoad(this.#size + 1, this.#buckets.length)) this.#resize(this.#buckets.length * 2);
    this.#buckets[hashBucketIndex(key, this.#buckets.length)].push([key, value]);
    this.#size += 1;
    return true;
  }

  /**
   * Value stored under `key`. O(1) expected.
   * @param {number} key
   * @returns {V}
   * @throws {RangeError} if `key` is absent (or not an integer)
   */
  get(key) {
    checkIntegerKey(key);
    const entry = this.#entry(key);
    if (entry === undefined) throw new RangeError(`key ${key} not found`);
    return entry[1];
  }

  /**
   * True if `key` is stored. O(1) expected.
   * @param {number} key
   * @returns {boolean}
   */
  contains(key) {
    return Number.isSafeInteger(key) && this.#entry(key) !== undefined;
  }

  /**
   * Deletes `key` from its chain. The capacity never shrinks. O(1) expected.
   * @param {number} key
   * @returns {boolean} true if removed, false if it was absent
   */
  remove(key) {
    if (!Number.isSafeInteger(key)) return false;
    const chain = this.#buckets[hashBucketIndex(key, this.#buckets.length)];
    const position = chain.findIndex(([k]) => k === key);
    if (position === -1) return false;
    chain.splice(position, 1);
    this.#size -= 1;
    return true;
  }

  /**
   * Number of stored keys. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * True when no key is stored. O(1).
   * @returns {boolean}
   */
  isEmpty() {
    return this.#size === 0;
  }

  /**
   * Number of buckets. O(1).
   * @returns {number}
   */
  capacity() {
    return this.#buckets.length;
  }

  /**
   * All keys, ascending. A hash table has no natural order, so we sort to give
   * callers (and tests) a deterministic answer. O(n log n).
   * @returns {number[]}
   */
  keys() {
    return this.items().map(([key]) => key);
  }

  /**
   * All `[key, value]` pairs sorted by key (copies: editing them does not touch the table). O(n log n).
   * @returns {Array<[number, V]>}
   */
  items() {
    /** @type {Array<[number, V]>} */
    const out = [];
    for (const chain of this.#buckets) for (const [key, value] of chain) out.push([key, value]);
    return out.sort((a, b) => a[0] - b[0]);
  }

  /**
   * The live entry for `key`, or undefined. Scans one chain.
   * @param {number} key
   * @returns {[number, V]|undefined}
   */
  #entry(key) {
    return this.#buckets[hashBucketIndex(key, this.#buckets.length)].find(([k]) => k === key);
  }

  /**
   * Re-buckets every entry into `newCapacity` chains: old buckets 0..cap-1, each
   * chain front to back, appended to the new chains. O(n + capacity).
   * @param {number} newCapacity
   */
  #resize(newCapacity) {
    const old = this.#buckets;
    this.#buckets = ChainingHashTable.#emptyBuckets(newCapacity);
    for (const chain of old) {
      for (const entry of chain) this.#buckets[hashBucketIndex(entry[0], newCapacity)].push(entry);
    }
  }

  /**
   * @template W
   * @param {number} capacity
   * @returns {Array<Array<[number, W]>>}
   */
  static #emptyBuckets(capacity) {
    return Array.from({ length: capacity }, () => []);
  }
}
