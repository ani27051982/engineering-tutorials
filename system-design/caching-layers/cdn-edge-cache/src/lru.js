/**
 * A least-recently-used store bounded by BYTES, not by entries. A CDN node
 * holds objects from 300 bytes (an API answer) to megabytes (a video
 * segment), so a limit on the number of entries says nothing about memory:
 * 10,000 thumbnails and 10,000 videos are very different caches.
 *
 * - `set` evicts from the least recently used end until the new object
 *   fits; an object bigger than `maxObjectBytes` is refused instead (one
 *   huge file would otherwise flush every small hot object).
 * - `get` moves the entry to the most recently used end.
 * - `onEvict` lets the owner clean its indexes (tags, variants).
 *
 * A JavaScript Map keeps insertion order, so delete-then-set moves a key to
 * the end and the first key is the least recently used: O(1) for all
 * operations.
 * @module lru
 *
 * @author Animesh Kumar Dubey
 */

export class ByteLru {
  /**
   * @param {{maxBytes: number, maxObjectBytes?: number, onEvict?: (key: string, value: object, why: string) => void}} o
   */
  constructor({ maxBytes, maxObjectBytes = Math.floor(maxBytes / 8), onEvict = () => {} }) {
    if (!(maxBytes > 0)) throw new RangeError('maxBytes must be > 0');
    this.maxBytes = maxBytes;
    this.maxObjectBytes = Math.min(maxObjectBytes, maxBytes);
    this.onEvict = onEvict;
    this.map = new Map(); // key -> {value, size}
    this.bytes = 0;
    this.evictions = 0;
    this.evictedBytes = 0;
    this.refused = 0;
  }

  /** @returns {number} */
  get size() {
    return this.map.size;
  }

  /** @param {string} key @returns {object|undefined} the value, now most recently used */
  get(key) {
    const e = this.map.get(key);
    if (!e) return undefined;
    this.map.delete(key);
    this.map.set(key, e);
    return e.value;
  }

  /** Reads without changing the order. */
  peek(key) {
    return this.map.get(key)?.value;
  }

  has(key) {
    return this.map.has(key);
  }

  /**
   * @param {string} key @param {object} value @param {number} size bytes
   * @returns {boolean} false when the object is too big to cache
   */
  set(key, value, size) {
    if (size > this.maxObjectBytes) {
      this.refused++;
      return false;
    }
    const old = this.map.get(key);
    if (old) {
      this.map.delete(key);
      this.bytes -= old.size;
    }
    while (this.bytes + size > this.maxBytes && this.map.size > 0) {
      const [k, e] = this.map.entries().next().value;
      this.map.delete(k);
      this.bytes -= e.size;
      this.evictions++;
      this.evictedBytes += e.size;
      this.onEvict(k, e.value, 'capacity');
    }
    this.map.set(key, { value, size });
    this.bytes += size;
    return true;
  }

  /** @param {string} key @returns {boolean} */
  delete(key) {
    const e = this.map.get(key);
    if (!e) return false;
    this.map.delete(key);
    this.bytes -= e.size;
    return true;
  }

  /** @returns {IterableIterator<string>} least recently used first */
  keys() {
    return this.map.keys();
  }
}
