/**
 * A least-recently-used cache built on Map.
 *
 * A JavaScript Map iterates in insertion order, so "delete then set" moves a
 * key to the most-recently-used end, and the first key in iteration order
 * is always the least recently used: O(1) get, set and eviction without a
 * hand-written doubly linked list.
 * @module lru
 *
 * @author Animesh Kumar Dubey
 */

/** Fixed-capacity LRU cache. */
export class LRUCache {
  /** @param {number} capacity maximum number of entries (>= 1) */
  constructor(capacity) {
    if (!Number.isInteger(capacity) || capacity < 1) throw new RangeError('capacity must be a positive integer');
    this.capacity = capacity;
    this.map = new Map();
    this.evictions = 0;
  }

  /**
   * Returns the value and marks the key as most recently used.
   * @param {string} key
   * @returns {*} the value, or undefined when absent
   */
  get(key) {
    if (!this.map.has(key)) return undefined;
    const value = this.map.get(key);
    // Re-insert so the key moves to the MRU end. Skipping this turns the
    // cache into FIFO and evicts the hottest links first.
    this.map.delete(key);
    this.map.set(key, value);
    return value;
  }

  /**
   * Inserts or replaces a value, evicting the least recently used entry
   * when full.
   * @param {string} key
   * @param {*} value
   */
  set(key, value) {
    if (this.map.has(key)) this.map.delete(key);
    else if (this.map.size >= this.capacity) {
      this.map.delete(this.map.keys().next().value);
      this.evictions++;
    }
    this.map.set(key, value);
  }

  /** @param {string} key @returns {boolean} true if something was removed */
  delete(key) {
    return this.map.delete(key);
  }

  /** @param {string} key @returns {boolean} presence, without touching recency */
  has(key) {
    return this.map.has(key);
  }

  /** @returns {number} number of entries */
  get size() {
    return this.map.size;
  }

  /** @returns {string[]} keys from least to most recently used */
  keys() {
    return [...this.map.keys()];
  }
}
