/**
 * Hash table with OPEN ADDRESSING and LINEAR PROBING: there are no chains;
 * every entry lives directly in a slot of one array. A key whose home slot
 * (`hashBucketIndex(key, capacity)`) is taken goes to the next slot, then the
 * next, wrapping round: the probe sequence is `home, home+1, home+2, ...`.
 *
 * Each slot is EMPTY, a TOMBSTONE or an entry.
 * - A lookup walks the probe sequence until it finds the key or meets an EMPTY
 *   slot ("the key would have been put here, so it is absent").
 * - `remove` therefore must NOT turn the slot back to EMPTY: that would cut the
 *   probe sequence of every key stored after it in the same cluster (remove 9
 *   from the cluster 1, 9, 17 and 17 becomes unreachable). It leaves a
 *   TOMBSTONE, which lookups walk past and inserts may reuse.
 * - Tombstones still occupy slots, so they count toward the load factor.
 *   Otherwise insert/remove churn could fill every slot with tombstones, and a
 *   lookup for a missing key would never meet an EMPTY slot: an endless loop.
 *
 * `put(k, v)` exactly:
 * 1. Probe until EMPTY or `k`, remembering the first tombstone. Found `k`:
 *    update in place, return false.
 * 2. `k` is new. If `4 * (size + tombstones + 1) > 3 * capacity`, rebuild:
 *    double the capacity if the LIVE keys alone need it
 *    (`4 * (size + 1) > 3 * capacity`), otherwise keep it (the rebuild then
 *    just clears the tombstones). Re-insert the live entries (old slots
 *    0..cap-1 in order) into an all-EMPTY table, then put `k` in the first
 *    EMPTY slot of its probe sequence.
 * 3. No rebuild: reuse the first tombstone seen in step 1, else the EMPTY slot
 *    that ended the probe.
 *
 * Invariants: `4 * (size + tombstones) <= 3 * capacity`, so at least a quarter
 * of the slots are EMPTY and every probe terminates. The capacity depends only
 * on the largest number of live keys so far (exactly as for the chaining table;
 * it never shrinks).
 *
 * @module datastructures/hashtable/linear-probing-hash-table
 *
 * @author Animesh Kumar Dubey
 */
import { INITIAL_HASH_TABLE_CAPACITY, checkIntegerKey, exceedsMaxLoad, hashBucketIndex } from './hash-bucket.js';

/** Marker for a slot whose entry was removed. Compared by identity. */
const TOMBSTONE = Symbol('tombstone');

/**
 * @template V
 * @typedef {null | typeof TOMBSTONE | [number, V]} Slot `null` means EMPTY
 */

/**
 * Integer-keyed hash table with open addressing and linear probing.
 *
 * | operation                          | expected | worst case |
 * |------------------------------------|----------|------------|
 * | put / get / contains / remove      | O(1)     | O(n) (one long cluster) |
 * | rebuild (inside put)               | O(n), amortized O(1) | |
 * | size / isEmpty / capacity          | O(1)     |            |
 * | keys / items                       | O(n log n) (sorted output) | |
 *
 * @template V
 */
export class LinearProbingHashTable {
  /** @type {Array<Slot<V>>} */
  #slots = new Array(INITIAL_HASH_TABLE_CAPACITY).fill(null);
  #size = 0;
  #tombstones = 0;

  /**
   * Stores `value` under `key` (see the module comment for the exact steps).
   * O(1) expected.
   * @param {number} key integer
   * @param {V} value
   * @returns {boolean} true if `key` was new, false if its value was replaced
   * @throws {RangeError} if `key` is not an integer
   */
  put(key, value) {
    checkIntegerKey(key);
    const capacity = this.#slots.length;
    let firstTombstone = -1;
    let slot = hashBucketIndex(key, capacity);
    // Step 1: walk the cluster. Terminates because >= 25% of slots are EMPTY.
    for (;;) {
      const current = this.#slots[slot];
      if (current === null) break;
      if (current === TOMBSTONE) {
        if (firstTombstone === -1) firstTombstone = slot;
      } else if (current[0] === key) {
        current[1] = value;
        return false;
      }
      slot = (slot + 1) % capacity;
    }

    // Step 2: a new key. Tombstones count as occupied for the load check.
    if (exceedsMaxLoad(this.#size + this.#tombstones + 1, capacity)) {
      const growBecauseOfLiveKeys = exceedsMaxLoad(this.#size + 1, capacity);
      this.#rebuild(growBecauseOfLiveKeys ? capacity * 2 : capacity);
      this.#slots[this.#firstEmptySlot(key)] = [key, value];
    } else if (firstTombstone !== -1) {
      // Step 3a: recycle the tombstone; it is earlier in the probe sequence.
      this.#slots[firstTombstone] = [key, value];
      this.#tombstones -= 1;
    } else {
      // Step 3b: the EMPTY slot that ended the probe.
      this.#slots[slot] = [key, value];
    }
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
    const slot = this.#findSlot(key);
    if (slot === -1) throw new RangeError(`key ${key} not found`);
    return /** @type {[number, V]} */ (this.#slots[slot])[1];
  }

  /**
   * True if `key` is stored. O(1) expected.
   * @param {number} key
   * @returns {boolean}
   */
  contains(key) {
    return Number.isSafeInteger(key) && this.#findSlot(key) !== -1;
  }

  /**
   * Removes `key`, leaving a TOMBSTONE (never EMPTY) so that keys further along
   * the same cluster stay reachable. O(1) expected.
   * @param {number} key
   * @returns {boolean} true if removed, false if it was absent
   */
  remove(key) {
    if (!Number.isSafeInteger(key)) return false;
    const slot = this.#findSlot(key);
    if (slot === -1) return false;
    this.#slots[slot] = TOMBSTONE;
    this.#size -= 1;
    this.#tombstones += 1;
    return true;
  }

  /**
   * Number of stored keys (tombstones not included). O(1).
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
   * Number of slots. O(1).
   * @returns {number}
   */
  capacity() {
    return this.#slots.length;
  }

  /**
   * All keys, ascending (deterministic, unlike the slot order). O(n log n).
   * @returns {number[]}
   */
  keys() {
    return this.items().map(([key]) => key);
  }

  /**
   * All `[key, value]` pairs sorted by key (copies). O(n log n).
   * @returns {Array<[number, V]>}
   */
  items() {
    /** @type {Array<[number, V]>} */
    const out = [];
    for (const slot of this.#slots) {
      if (slot !== null && slot !== TOMBSTONE) out.push([slot[0], slot[1]]);
    }
    return out.sort((a, b) => a[0] - b[0]);
  }

  /**
   * Slot holding `key`, or -1. Walks past tombstones, stops at the first EMPTY slot.
   * @param {number} key
   * @returns {number}
   */
  #findSlot(key) {
    const capacity = this.#slots.length;
    for (let slot = hashBucketIndex(key, capacity); ; slot = (slot + 1) % capacity) {
      const current = this.#slots[slot];
      if (current === null) return -1;
      if (current !== TOMBSTONE && current[0] === key) return slot;
    }
  }

  /**
   * First EMPTY slot on `key`'s probe sequence (used right after a rebuild,
   * when there are no tombstones).
   * @param {number} key
   * @returns {number}
   */
  #firstEmptySlot(key) {
    const capacity = this.#slots.length;
    let slot = hashBucketIndex(key, capacity);
    while (this.#slots[slot] !== null) slot = (slot + 1) % capacity;
    return slot;
  }

  /**
   * Re-inserts the live entries (old slots 0..cap-1, in order) into an
   * all-EMPTY array of `newCapacity` slots; tombstones are dropped. O(n + capacity).
   * @param {number} newCapacity
   */
  #rebuild(newCapacity) {
    const old = this.#slots;
    this.#slots = new Array(newCapacity).fill(null);
    this.#tombstones = 0;
    for (const entry of old) {
      if (entry !== null && entry !== TOMBSTONE) this.#slots[this.#firstEmptySlot(entry[0])] = entry;
    }
  }
}
