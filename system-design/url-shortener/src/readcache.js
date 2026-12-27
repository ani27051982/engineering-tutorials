/**
 * The read path of the scaled service: an in-process cache with a TTL in
 * front of the sharded store, plus a separate negative cache for codes
 * that do not exist.
 *
 * - Positive entries live for `ttlMs` (default 5 minutes), never past the
 *   link's own expiry. The TTL is what bounds staleness across instances:
 *   when a link is deleted on instance A, instance B may keep redirecting
 *   for ttlMs (counted from its last database read, which itself can still
 *   see the live link for as long as the followers lag).
 * - Negative entries ("this code does not exist") live for `negativeTtlMs`
 *   (default 10 s) in their OWN LRU. A scan of random codes therefore can
 *   neither evict hot links from the positive cache nor reach the database
 *   twice for the same guessed code within the TTL, as long as the code is
 *   still among the last `negativeCapacity` (10,000) unknown ones.
 * - Creating a link on this instance deletes its negative entry at once
 *   (read-your-writes here); other instances see the new link once their
 *   negative entry expires, so the negative TTL is kept short.
 * - Deleting a link on this instance caches the tombstone at once: a
 *   follower that has not applied the delete yet would still answer with
 *   the live link, and that answer would then be cached for ttlMs.
 * - A database read that was under way during a create, update or delete may
 *   carry the old answer, so it is never written to the cache.
 * - Single flight: concurrent misses for one code share one store read, so
 *   a hot link whose entry expires does not stampede the database.
 * @module readcache
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { LRUCache } from './lru.js';

/** Cache-aside read cache with TTLs and an optional negative cache. */
export class TieredReadCache {
  /**
   * @param {object} store anything with async get/insert/update/delete (ShardedStore, SlowStore)
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {number} [options.capacity=10000] positive entries
   * @param {number} [options.ttlMs=300000]
   * @param {boolean} [options.negative=true] cache "not found"
   * @param {number} [options.negativeCapacity=10000]
   * @param {number} [options.negativeTtlMs=10000]
   * @param {boolean} [options.enabled=true] false: every read goes to the store (the "no cache" baseline)
   */
  constructor(store, { clock = systemClock, capacity = 10_000, ttlMs = 300_000, negative = true, negativeCapacity = 10_000, negativeTtlMs = 10_000, enabled = true } = {}) {
    this.store = store;
    Object.assign(this, { clock, ttlMs, negative, negativeTtlMs, enabled });
    this.positive = new LRUCache(capacity);
    this.negativeCache = new LRUCache(negativeCapacity);
    this.inflight = new Map();
    this.hits = 0;
    this.negativeHits = 0;
    this.misses = 0;
    this.expired = 0;
    this.coalesced = 0;
  }

  /**
   * @param {string} code
   * @returns {Promise<object|null>} the record (tombstones included) or null
   */
  async get(code) {
    if (!this.enabled) {
      this.misses++;
      return this.store.get(code);
    }
    const now = this.clock.now();
    const p = this.positive.get(code);
    if (p) {
      if (p.expiresAt > now) {
        this.hits++;
        return { ...p.record };
      }
      this.positive.delete(code);
      this.expired++;
    }
    if (this.negative) {
      const n = this.negativeCache.get(code);
      if (n) {
        if (n.expiresAt > now) {
          this.negativeHits++;
          return null;
        }
        this.negativeCache.delete(code);
      }
    }
    const pending = this.inflight.get(code);
    if (pending) {
      this.coalesced++;
      const r = await pending;
      return r ? { ...r } : null;
    }
    this.misses++;
    const load = this.store.get(code); // errors propagate and are not cached
    this.inflight.set(code, load);
    try {
      const record = await load;
      // Gone from the map: a write overtook this read, so its answer may be old.
      if (this.inflight.get(code) === load) this.#remember(code, record, now);
      return record ? { ...record } : null;
    } finally {
      if (this.inflight.get(code) === load) this.inflight.delete(code);
    }
  }

  #remember(code, record, now) {
    if (record) {
      let expiresAt = now + this.ttlMs;
      // Read again when the link expires. A link that is expired already stays
      // so, and is cached like any other (the service checks the expiry on
      // every redirect): otherwise each click on it would read the database.
      const linkEnds = record.expiresAt ? Date.parse(record.expiresAt) : Infinity;
      if (linkEnds > now) expiresAt = Math.min(expiresAt, linkEnds);
      this.positive.set(code, { record, expiresAt });
    } else if (this.negative) {
      this.negativeCache.set(code, { expiresAt: now + this.negativeTtlMs });
    }
  }

  /** @param {object} record */
  async insert(record) {
    await this.store.insert(record);
    this.invalidate(record.code); // read-your-writes on this instance
  }

  /** @param {string} code @param {object} fields */
  async update(code, fields) {
    const ok = await this.store.update(code, fields);
    this.invalidate(code);
    return ok;
  }

  /** @param {string} code */
  async delete(code) {
    const ok = await this.store.delete(code);
    // Deleted here before: keep that, or the next read asks a follower again.
    if (!ok && this.positive.get(code)?.record.deleted) return false;
    this.invalidate(code);
    if (ok && this.enabled) this.positive.set(code, { record: { code, deleted: true }, expiresAt: this.clock.now() + this.ttlMs });
    return ok;
  }

  /** Forgets what is known about a code, including a read that is still under way. */
  invalidate(code) {
    this.inflight.delete(code);
    this.positive.delete(code);
    this.negativeCache.delete(code);
  }

  /** @returns {object} counters and sizes */
  stats() {
    const lookups = this.hits + this.negativeHits + this.misses + this.coalesced;
    return {
      hits: this.hits,
      negativeHits: this.negativeHits,
      misses: this.misses,
      coalesced: this.coalesced,
      expired: this.expired,
      hitRatio: lookups === 0 ? 0 : (this.hits + this.negativeHits) / lookups,
      size: this.positive.size,
      negativeSize: this.negativeCache.size,
      evictions: this.positive.evictions,
    };
  }
}
