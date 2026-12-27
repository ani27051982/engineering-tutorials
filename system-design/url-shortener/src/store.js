/**
 * Storage layer: a slow durable store with an LRU cache in front of it,
 * using the cache-aside pattern.
 *
 * Cache-aside (lazy loading): reads check the cache first; on a miss they
 * read the store and populate the cache. Writes go to the store first and
 * then invalidate the cache entry. URL shorteners are read-heavy (100:1)
 * and links rarely change, so a small cache of hot links absorbs most
 * reads: link popularity follows a power law.
 * @module store
 *
 * @author Animesh Kumar Dubey
 */

import { LRUCache } from './lru.js';

/** Thrown when inserting a code that already exists. */
export class DuplicateKeyError extends Error {
  /** @param {string} code */
  constructor(code) {
    super(`code already exists: ${code}`);
    this.name = 'DuplicateKeyError';
    this.code = code;
  }
}

/** Thrown when the database cannot answer in time (overload, node down). Maps to 503. */
export class StoreUnavailableError extends Error {
  /** @param {string} [message] */
  constructor(message = 'store unavailable') {
    super(message);
    this.name = 'StoreUnavailableError';
  }
}

/**
 * Stand-in for the database (DynamoDB, Cassandra, Postgres...). Async like
 * a real client, with an optional artificial latency, and it counts reads
 * and writes so tests can prove the cache is doing its job.
 */
export class SlowStore {
  /** @param {{latencyMs?: number}} [options] */
  constructor({ latencyMs = 0 } = {}) {
    this.latencyMs = latencyMs;
    this.rows = new Map();
    this.reads = 0;
    this.writes = 0;
  }

  async #pause() {
    if (this.latencyMs > 0) await new Promise((resolve) => setTimeout(resolve, this.latencyMs));
  }

  /**
   * @param {string} code
   * @returns {Promise<object|null>} a copy of the record, or null
   */
  async get(code) {
    this.reads++;
    await this.#pause();
    const row = this.rows.get(code);
    return row ? { ...row } : null;
  }

  /**
   * Inserts a new record; fails if the code exists (a conditional put,
   * like DynamoDB's attribute_not_exists or a SQL primary key).
   * @param {object} record must have a `code`
   * @returns {Promise<void>}
   */
  async insert(record) {
    this.writes++;
    await this.#pause();
    if (this.rows.has(record.code)) throw new DuplicateKeyError(record.code);
    this.rows.set(record.code, { ...record });
  }

  /**
   * Replaces fields of an existing record.
   * @param {string} code
   * @param {object} fields
   * @returns {Promise<boolean>} false if the code does not exist
   */
  async update(code, fields) {
    this.writes++;
    await this.#pause();
    const row = this.rows.get(code);
    if (!row) return false;
    this.rows.set(code, { ...row, ...fields });
    return true;
  }

  /**
   * Deletes a record by replacing it with a tombstone, so the code can
   * never be registered again by someone else.
   * @param {string} code
   * @param {number} [atMs] deletion time
   * @returns {Promise<boolean>} false if there was nothing to delete
   */
  async delete(code, atMs = Date.now()) {
    this.writes++;
    await this.#pause();
    const row = this.rows.get(code);
    if (!row || row.deleted) return false;
    this.rows.set(code, { code, deleted: true, deletedAt: new Date(atMs).toISOString() });
    return true;
  }
}

/**
 * Cache-aside wrapper around a store. Counts hits and misses.
 *
 * Only found records are cached. Caching "not found" with no expiry would
 * make a code that is looked up just before it is created (or a custom
 * alias someone probed) stay invisible until it is evicted. The scaled
 * read path (readcache.js) does cache "not found", but in a separate LRU,
 * with a short TTL, and clears the entry when this instance creates the code.
 *
 * A store read that was under way during an update or delete may carry the
 * old row. It is not cached: here nothing would ever remove it again except
 * eviction.
 */
export class CachedStore {
  /**
   * @param {SlowStore} store the source of truth
   * @param {{capacity?: number}} [options] cache size in entries
   */
  constructor(store, { capacity = 1000 } = {}) {
    this.store = store;
    this.cache = new LRUCache(capacity);
    this.loading = new Map(); // code -> { readers }, only while store reads are under way
    this.hits = 0;
    this.misses = 0;
  }

  /**
   * @param {string} code
   * @returns {Promise<object|null>}
   */
  async get(code) {
    const cached = this.cache.get(code);
    if (cached !== undefined) {
      this.hits++;
      return { ...cached };
    }
    this.misses++;
    const load = this.loading.get(code) ?? { readers: 0 };
    load.readers++;
    this.loading.set(code, load);
    try {
      const row = await this.store.get(code);
      if (row && this.loading.get(code) === load) this.cache.set(code, row);
      return row ? { ...row } : row;
    } finally {
      if (--load.readers === 0 && this.loading.get(code) === load) this.loading.delete(code);
    }
  }

  #invalidate(code) {
    this.cache.delete(code);
    this.loading.delete(code); // reads under way no longer find their entry, so they do not cache
  }

  /**
   * Writes through to the store. The new record is not put in the cache:
   * most links are never clicked, so caching on write would push hot links
   * out for cold ones.
   * @param {object} record
   */
  async insert(record) {
    await this.store.insert(record);
  }

  /**
   * Updates the store, then deletes the cached copy (invalidate, never
   * update-in-place: if two writers race, the next read reloads the truth).
   * @param {string} code
   * @param {object} fields
   * @returns {Promise<boolean>}
   */
  async update(code, fields) {
    const ok = await this.store.update(code, fields);
    this.#invalidate(code);
    return ok;
  }

  /**
   * Deletes in the store (tombstone), then drops the cached copy.
   * @param {string} code
   * @returns {Promise<boolean>}
   */
  async delete(code) {
    const ok = await this.store.delete(code);
    this.#invalidate(code);
    return ok;
  }

  /** @returns {{hits: number, misses: number, hitRatio: number, size: number, evictions: number}} */
  stats() {
    const total = this.hits + this.misses;
    return {
      hits: this.hits,
      misses: this.misses,
      hitRatio: total === 0 ? 0 : this.hits / total,
      size: this.cache.size,
      evictions: this.cache.evictions,
    };
  }
}
