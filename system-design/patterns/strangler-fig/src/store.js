/**
 * A tiny database with a change log, used for both sides of the
 * migration: the legacy monolith's tables (ORD_HDR, CUST_MST) and the new
 * services' stores (orders, customers).
 *
 * Every write gets the next log sequence number (LSN) and appends one
 * entry to the log, like a MySQL binlog or a Postgres WAL that a CDC tool
 * (Debezium, DMS) reads. Each record keeps:
 *
 *   version        its own version in this store (1, 2, 3...)
 *   sourceVersion  for a copied record, the version it was copied from
 *                  (the migration's ordering key, see upsertIfNewer)
 *   origin         who wrote it: 'app', 'backfill', 'cdc', 'sync', 'dual'
 *   lsn            the LSN of its last write
 *
 * `origin` is what stops replication loops: a CDC consumer skips entries
 * that another replicator wrote.
 * @module store
 *
 * @author Animesh Kumar Dubey
 */

import { ReadOnlyError } from './errors.js';

/** Origins written by a replicator (never by the application itself). */
export const REPLICATED = Object.freeze(['backfill', 'cdc', 'sync']);

export class ChangeLogStore {
  /**
   * @param {object} o
   * @param {string} o.name for errors and metrics
   * @param {{now(): number}} o.timers
   */
  constructor({ name, timers }) {
    this.name = name;
    this.timers = timers;
    this.tables = new Map();
    this.log = [];
    this.readOnlyTables = new Set();
    this.checkpoints = new Map();
    this.writes = 0;
    this.rejectedWrites = 0;
  }

  #table(table) {
    let t = this.tables.get(table);
    if (!t) {
      t = new Map();
      this.tables.set(table, t);
    }
    return t;
  }

  /** @returns {number} LSN of the newest change (0 when empty) */
  get headLsn() {
    return this.log.length;
  }

  /**
   * @param {string} table @param {string} key
   * @returns {{value: object, version: number, sourceVersion: number, origin: string, updatedAt: number, lsn: number}|undefined} a copy
   */
  get(table, key) {
    const r = this.tables.get(table)?.get(key);
    return r ? { ...r, value: structuredClone(r.value) } : undefined;
  }

  /**
   * The stored record itself, without a copy: only for read-only scans
   * (drift sampling) where copying every row every second would dominate.
   */
  peek(table, key) {
    return this.tables.get(table)?.get(key);
  }

  /** @param {string} table @returns {IterableIterator<[string, object]>} stored records, unsorted, not copied */
  records(table) {
    return (this.tables.get(table) ?? new Map()).entries();
  }

  /**
   * Writes one record (a new version) and appends it to the log.
   *
   * A write that is not a copy keeps the record's source version: it builds
   * on that copy, so a change event for the same or an older source version
   * that is replayed later stays a duplicate or stale and cannot undo it.
   * @param {string} table @param {string} key @param {object} value
   * @param {{origin?: string, sourceVersion?: number}} [o]
   * @returns {{version: number, lsn: number}}
   */
  put(table, key, value, { origin = 'app', sourceVersion } = {}) {
    if (origin === 'app' && this.readOnlyTables.has(table)) {
      this.rejectedWrites++;
      throw new ReadOnlyError(this.name);
    }
    const t = this.#table(table);
    const cur = t.get(key);
    const version = (cur?.version ?? 0) + 1;
    const at = this.timers.now();
    const lsn = this.log.length + 1;
    t.set(key, { value: structuredClone(value), version, sourceVersion: sourceVersion ?? cur?.sourceVersion ?? 0, origin, updatedAt: at, lsn });
    this.log.push({ lsn, table, key, value: structuredClone(value), version, origin, at });
    this.writes++;
    return { version, lsn };
  }

  /**
   * The migration's write: apply a copy of source version `sourceVersion`
   * only if this store does not already hold that version or a newer one.
   * Backfill and CDC both write through here, so whichever arrives last,
   * the newest source version wins, a replayed CDC event is a no-op, and a
   * backfill that read a row before a CDC update cannot overwrite it.
   * @returns {'applied'|'duplicate'|'stale'}
   */
  upsertIfNewer(table, key, value, sourceVersion, origin) {
    const cur = this.tables.get(table)?.get(key);
    if (cur && cur.sourceVersion === sourceVersion) return 'duplicate';
    if (cur && cur.sourceVersion > sourceVersion) return 'stale';
    this.put(table, key, value, { origin, sourceVersion });
    return 'applied';
  }

  /**
   * Log entries after `lsn`, oldest first.
   * @param {number} lsn @param {number} [limit=Infinity]
   */
  changesSince(lsn, limit = Infinity) {
    return this.log.slice(lsn, Math.min(this.log.length, lsn + limit));
  }

  /**
   * A replicator's checkpoint kept in the target store (like Debezium's
   * offsets table): the newest source LSN fully applied here. The new
   * services read it to say how fresh they are (X-Applied-Lsn).
   * @param {string} name @param {number} [lsn] sets it when given
   * @returns {number}
   */
  checkpoint(name, lsn) {
    if (lsn !== undefined) this.checkpoints.set(name, lsn);
    return this.checkpoints.get(name) ?? 0;
  }

  /** @param {string} table @returns {string[]} keys in sorted order */
  keys(table) {
    return [...(this.tables.get(table)?.keys() ?? [])].sort();
  }

  /** @param {string} table @returns {number} */
  size(table) {
    return this.tables.get(table)?.size ?? 0;
  }
}
