/**
 * The query cache: read path, store check and invalidation engine.
 *
 * Read:   look the key up; fresh -> answer. Stale but inside `maxStaleMs` ->
 *         answer now, rebuild behind. Otherwise load from the database
 *         (coalesced and capped) and answer from that. A reader goes round
 *         the cache only while it cannot get its own write there: the feed
 *         has not delivered it, or the running load began before it.
 * Change: the feed calls `apply` with every commit in LSN order; the
 *         strategy names the entries it can alter; each one is repaired in
 *         place, marked stale, or dropped.
 * Store:  a loaded answer belongs to a snapshot (its LSN). Changes that were
 *         applied while it travelled have already looked for entries to
 *         clear and did not find this one. So before storing, replay them
 *         from the recent log against the new entry.
 *
 * An entry carries the time its answer stopped being true (`staleSince`, the
 * commit time of the first change that altered it). That is what makes the
 * staleness bound a real bound and not "time since we noticed".
 * @module query-cache
 *
 * @author Animesh Kumar Dubey
 */

import { footprintOf } from './footprint.js';
import { Loader } from './loader.js';
import { sameVisible } from './query.js';

/**
 * @typedef {object} Entry
 * @property {string} key
 * @property {import('./query.js').Query} query
 * @property {object[]|null} rows may hold more rows than the page shows (in-place headroom)
 * @property {number|null} count
 * @property {number[]} ids rows the answer depends on
 * @property {number} lsn the snapshot the answer belongs to
 * @property {number} storedAt
 * @property {number} triedAt when the last rebuild behind it started; `storedAt` before the first one
 * @property {import('./footprint.js').Footprint} footprint
 * @property {number|null} staleSince null while no applied change has altered the answer
 */

/** @returns {boolean} true for a change that no result shows, like stock 41 -> 40 */
const isInvisible = (change) => change.old !== null && change.new !== null && sameVisible(change.old, change.new);

/** A cache of query results in front of a Database. */
export class QueryCache {
  /**
   * @param {object} o
   * @param {import('./database.js').Database} o.db
   * @param {object} o.strategy one of `strategies.js`
   * @param {object} o.timers
   * @param {number} [o.ttlMs=60000] the last line of defence: no entry outlives it
   * @param {number} [o.maxEntries=10000]
   * @param {number} [o.maxStaleMs=0] how long after a change the old answer may still be served; 0 drops it at once
   * @param {number} [o.rebuildEveryMs=0] shortest time between two background rebuilds of one key, failed ones included
   * @param {number} [o.maxLoads=4] loads at once over all keys
   * @param {boolean} [o.coalesce=true]
   * @param {boolean} [o.storeCheck=true] false brings back the store race of example 6
   * @param {number} [o.logSize=1000] recent changes kept for the store check
   */
  constructor({ db, strategy, timers, ttlMs = 60_000, maxEntries = 10_000, maxStaleMs = 0, rebuildEveryMs = 0, maxLoads = 4, coalesce = true, storeCheck = true, logSize = 1000 }) {
    Object.assign(this, { db, strategy, timers, ttlMs, maxEntries, maxStaleMs, rebuildEveryMs, storeCheck, logSize });
    this.loader = new Loader({ maxLoads, coalesce });
    /** @type {Map<string, Entry>} in least-recently-used order */
    this.entries = new Map();
    /** LSN of the last change the engine applied. */
    this.applied = db.table.lsn;
    /** Recent changes with consecutive LSNs, the last one being `applied`. */
    this.log = [];
    this.stats = {
      hit: 0, stale: 0, miss: 0, coalesced: 0, bypass: 0, expired: 0, evicted: 0,
      changes: 0, invisibleChanges: 0, duplicateChanges: 0, gaps: 0,
      invalidated: 0, updatedInPlace: 0, storesRejected: 0, refreshErrors: 0,
    };
  }

  /**
   * Answers a query.
   * @param {import('./query.js').Query} q a normalised query
   * @param {{minLsn?: number}} [o] `minLsn`: the answer must include this commit (read your own writes)
   * @returns {Promise<{source: 'hit'|'stale'|'miss'|'coalesced'|'bypass', lsn: number, staleMs: number, rows: object[]|null, count: number|null}>}
   */
  async read(q, { minLsn = 0 } = {}) {
    // The key is fixed before the database read: group versions rely on it.
    const key = this.strategy.keyOf(q);
    const entry = this.#lookup(key);
    if (entry) {
      const isStale = entry.staleSince !== null;
      // "Applied, and the entry is still fresh" proves that the write does not
      // alter it, but only with a strategy that finds every altered entry.
      const seesOwnWrite = entry.lsn >= minLsn || (this.applied >= minLsn && !isStale && !this.strategy.missesChanges);
      if (seesOwnWrite && !isStale) return this.#answer('hit', q, entry);
      const now = this.timers.now(); // read once, so the age that is reported is the age that was checked
      if (seesOwnWrite && now - entry.staleSince <= this.maxStaleMs) {
        this.#refreshBehind(key, q, entry);
        return this.#answer('stale', q, entry, now);
      }
      if (this.applied < minLsn) return this.#bypass(q);
      // The write has arrived and the entry lacks it: load, so that one reader renews the entry for all.
    }
    const { shared, result } = this.loader.load(key, () => this.#load(key, q));
    const loaded = await result;
    // A shared load may have read its snapshot before the caller's own write.
    if (loaded.lsn < minLsn) return this.#bypass(q);
    return this.#answer(shared ? 'coalesced' : 'miss', q, loaded);
  }

  #lookup(key) {
    const entry = this.entries.get(key);
    if (!entry) return undefined;
    if (this.isExpired(entry)) {
      this.stats.expired++;
      this.#drop(entry);
      return undefined;
    }
    this.entries.delete(key); // move to the recently used end
    this.entries.set(key, entry);
    return entry;
  }

  /** @returns {boolean} true once the TTL is over; the next read of the key drops the entry */
  isExpired(entry) {
    return this.timers.now() - entry.storedAt >= this.ttlMs;
  }

  #answer(source, q, from, now = this.timers.now()) {
    this.stats[source]++;
    return {
      source,
      lsn: from.lsn,
      staleMs: from.staleSince !== null ? now - from.staleSince : 0,
      rows: from.rows && from.rows.slice(0, q.limit),
      count: from.count,
    };
  }

  /** Straight to the database, for a reader whose own write the cache has not seen yet. */
  async #bypass(q) {
    return this.#answer('bypass', q, { ...(await this.db.query(q)), staleSince: null });
  }

  #refreshBehind(key, q, entry) {
    // Counted from the last attempt: a rebuild that fails stores nothing, and
    // without this a database in trouble would get one query per stale read.
    if (this.loader.has(key) || this.timers.now() - entry.triedAt < this.rebuildEveryMs) return;
    entry.triedAt = this.timers.now();
    // The reader already has an answer, so a failed rebuild is only counted;
    // once the stale bound is passed, readers wait for the load and see the error.
    this.loader.load(key, () => this.#load(key, q)).result.catch(() => this.stats.refreshErrors++);
  }

  async #load(key, q) {
    const asked = { ...q, limit: this.strategy.fetchLimit(q) };
    const { lsn, ids, rows, count } = await this.db.query(asked);
    const now = this.timers.now();
    const entry = { key, query: q, ids, rows, count, lsn, storedAt: now, triedAt: now, footprint: footprintOf(asked, rows), staleSince: null };
    this.#store(entry);
    return entry;
  }

  /** Replays the changes this answer missed on its way here, then stores it. */
  #store(entry) {
    if (this.storeCheck && entry.lsn < this.applied) {
      const known = this.applied - this.log.length;
      if (entry.lsn < known) {
        this.stats.storesRejected++; // the log no longer reaches back that far, so nobody can prove the answer right
        return;
      }
      for (const change of this.log.slice(entry.lsn - known)) {
        if (entry.staleSince !== null) break;
        if (isInvisible(change)) continue; // the same rule as in `apply`
        if (this.strategy.touches(entry, change) && !this.strategy.update(entry, change)) entry.staleSince = change.at;
      }
    }
    const old = this.entries.get(entry.key);
    if (old) this.#drop(old);
    if (entry.staleSince !== null) {
      this.stats.storesRejected++;
      if (this.maxStaleMs === 0) return;
    } else this.strategy.add(entry);
    this.entries.set(entry.key, entry);
    if (this.entries.size > this.maxEntries) {
      this.stats.evicted++;
      this.#drop(this.entries.values().next().value);
    }
  }

  /** Removes an entry from the cache and, unless it is already out, from the strategy's index. */
  #drop(entry) {
    if (entry.staleSince === null) this.strategy.remove(entry);
    this.entries.delete(entry.key);
  }

  /** Forgets every result. */
  clear() {
    for (const entry of [...this.entries.values()]) this.#drop(entry);
  }

  /**
   * Applies one change from the feed.
   * @param {import('./table.js').Change} change
   */
  apply(change) {
    if (change.lsn <= this.applied) {
      this.stats.duplicateChanges++;
      return;
    }
    if (change.lsn > this.applied + 1) {
      // Something was lost and nobody can say which results it touched.
      this.stats.gaps++;
      this.clear();
      this.log = [];
      this.applied = change.lsn;
      return;
    }
    this.applied = change.lsn;
    this.log.push(change);
    if (this.log.length > this.logSize) this.log.shift();
    this.stats.changes++;
    if (isInvisible(change)) {
      this.stats.invisibleChanges++;
      return;
    }
    for (const entry of this.strategy.affected(change)) {
      if (entry.lsn >= change.lsn) continue; // the answer was read after this commit and already contains it
      if (this.strategy.update(entry, change)) this.stats.updatedInPlace++;
      else this.#invalidate(entry, change);
    }
  }

  #invalidate(entry, change) {
    this.stats.invalidated++;
    if (this.maxStaleMs === 0) {
      this.#drop(entry);
      return;
    }
    // Keep the old answer for a while, but stop matching it: it is wrong already.
    this.strategy.remove(entry);
    entry.staleSince = change.at;
  }
}
