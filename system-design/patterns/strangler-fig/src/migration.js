/**
 * Moving the data: backfill, change data capture (CDC), the dual-write
 * alternative, verification by checksums per key range, and repair.
 *
 * The order that makes it correct:
 *
 *   1. Start CDC at the current head of the legacy log (remember the LSN).
 *   2. Backfill every existing row through the ACL, in key ranges, in
 *      parallel workers, throttled so the monolith's database keeps serving.
 *   3. CDC applies every change made since step 1, in log order.
 *   Backfill and CDC both write with upsertIfNewer (newest source version
 *   wins), so it does not matter which of them reaches a key first, and a
 *   CDC event replayed after a crash is a no-op.
 *   4. Verify: checksums per key range on both sides (through the ACL,
 *      because the schemas differ), bisect the ranges that differ, repair
 *      the keys found.
 * @module migration
 *
 * @author Animesh Kumar Dubey
 */

import { AclError, mappings } from './acl.js';
import { canonical } from './diff.js';
import { hash32 } from './hash.js';
import { REPLICATED } from './store.js';

/** Paces work to at most `perSec` units a second on `timers` (shared by all workers). */
export class Pacer {
  constructor(timers, perSec) {
    this.timers = timers;
    this.perSec = perSec;
    this.nextFree = 0;
  }

  /** Waits until `n` more units are allowed. */
  async take(n) {
    if (!(this.perSec > 0 && this.perSec < Infinity)) return;
    const now = this.timers.now();
    const start = Math.max(now, this.nextFree);
    this.nextFree = start + (n / this.perSec) * 1000;
    if (start > now) await this.timers.sleep(start - now);
  }
}

/**
 * Change data capture from one store to another: reads the source's log
 * in order, translates each change through the map, applies it to the
 * target with upsertIfNewer, and keeps its position as a checkpoint in the
 * target store. Used forward (legacy to new, through the ACL) and in
 * reverse after a cutover (new to legacy, so a rollback loses nothing).
 */
export class Replicator {
  /**
   * @param {object} o
   * @param {string} [o.name='cdc'] its checkpoint name in the target
   * @param {import('./store.js').ChangeLogStore} o.source
   * @param {import('./store.js').ChangeLogStore} o.target
   * @param {object} [o.map] from mappings()
   * @param {object} o.timers
   * @param {number} [o.pollMs=100]
   * @param {number} [o.batch=500]
   * @param {number} [o.applyMs=0] modelled cost per applied event
   * @param {number} [o.checkpointEvery=1] events between checkpoint writes while there is a backlog
   *   (it is also written when the log head is reached)
   * @param {string[]} [o.tables] source tables to follow (default: every mapped table)
   */
  constructor({ name = 'cdc', source, target, map = mappings(), timers, pollMs = 100, batch = 500, applyMs = 0, checkpointEvery = 1, tables = null }) {
    Object.assign(this, { name, source, target, map, timers, pollMs, batch, applyMs, checkpointEvery });
    this.tables = tables ? new Set(tables) : null;
    this.position = target.checkpoint(name);
    this.sinceCheckpoint = 0;
    this.running = false;
    this.handle = null;
    this.stats = { applied: 0, duplicate: 0, stale: 0, skipped: 0, deadLettered: 0, batches: 0, crashes: 0 };
    this.deadLetters = [];
  }

  /** Starts from a given LSN (step 1: the head at the start of the backfill). */
  startAt(lsn) {
    this.position = lsn;
    this.target.checkpoint(this.name, lsn);
    return this;
  }

  /** @returns {number} source changes not yet applied */
  lagEvents() {
    return this.source.headLsn - this.position;
  }

  /** @returns {number} age in ms of the oldest change not yet applied (0 when caught up) */
  lagMs() {
    const next = this.source.log[this.position];
    return next ? this.timers.now() - next.at : 0;
  }

  /**
   * Applies one batch. Returns the number of log entries consumed.
   * @returns {Promise<number>}
   */
  async step() {
    const changes = this.source.changesSince(this.position, this.batch);
    if (changes.length === 0) return 0;
    this.stats.batches++;
    const work = new Set(changes.filter((c) => !REPLICATED.includes(c.origin) && (!this.tables || this.tables.has(c.table)) && this.map[c.table]));
    if (this.applyMs > 0 && work.size > 0) await this.timers.sleep(this.applyMs * work.size);
    for (const c of changes) {
      if (c.lsn <= this.position) continue; // a crash reset the position meanwhile
      if (!work.has(c)) this.stats.skipped++;
      else {
        const m = this.map[c.table];
        try {
          // The log entry carries the source version it wrote: the ordering key.
          const result = this.target.upsertIfNewer(m.target, m.key(c.key), m.toDomain(c.value), c.version, this.name === 'cdc' ? 'cdc' : 'sync');
          this.stats[result]++;
        } catch (err) {
          if (!(err instanceof AclError)) throw err;
          // A poison row: park it, keep the stream moving, alert on the count.
          this.stats.deadLettered++;
          this.deadLetters.push({ lsn: c.lsn, table: c.table, key: c.key, error: err.message });
        }
      }
      this.position = c.lsn;
      if (++this.sinceCheckpoint >= this.checkpointEvery) {
        this.target.checkpoint(this.name, this.position);
        this.sinceCheckpoint = 0;
      }
    }
    // Caught up: say so. Otherwise the last few changes of a quiet stream
    // would look unapplied (X-Applied-Lsn, the read-your-writes token) until
    // `checkpointEvery` more arrive.
    if (this.sinceCheckpoint > 0 && this.position === this.source.headLsn) {
      this.target.checkpoint(this.name, this.position);
      this.sinceCheckpoint = 0;
    }
    return changes.length;
  }

  /** Polls every pollMs until stop(). */
  start() {
    if (this.running) return this;
    this.running = true;
    const tick = async () => {
      if (!this.running) return;
      try {
        while (this.running && (await this.step()) === this.batch);
      } finally {
        if (this.running) this.handle = this.timers.setTimeout(tick, this.pollMs);
      }
    };
    this.handle = this.timers.setTimeout(tick, this.pollMs);
    return this;
  }

  stop() {
    this.running = false;
    this.timers.clearTimeout(this.handle);
    return this;
  }

  /**
   * The consumer process dies: everything since the last checkpoint is
   * forgotten and will be read again (at-least-once delivery).
   */
  crash() {
    this.stop();
    this.stats.crashes++;
    this.position = this.target.checkpoint(this.name);
    this.sinceCheckpoint = 0;
    return this;
  }

  /** Runs batches until caught up (tests and cutover). */
  async drain() {
    while ((await this.step()) > 0);
  }
}

/**
 * Copies every existing row of a legacy table, split into contiguous key
 * ranges processed by parallel workers, paced so the legacy database is
 * not overloaded.
 * @param {object} o
 * @param {import('./store.js').ChangeLogStore} o.source
 * @param {import('./store.js').ChangeLogStore} o.target
 * @param {string} o.table legacy table
 * @param {object} o.timers
 * @param {object} [o.map]
 * @param {number} [o.workers=4]
 * @param {number} [o.chunk=100] rows per read
 * @param {number} [o.rowsPerSec=Infinity] total pace across workers (protects the legacy database)
 * @param {number} [o.readMs=0] modelled time to read one chunk from the legacy database
 * @param {number} [o.writeDelayMs=0] time between reading a chunk and writing it (the race window)
 * @param {boolean} [o.guarded=true] write with upsertIfNewer; false = blind write (the bug)
 * @returns {Promise<{rows: number, workers: number, durationMs: number, applied: number, stale: number, duplicate: number, deadLettered: number}>}
 */
export async function backfill({ source, target, table, timers, map = mappings(), workers = 4, chunk = 100, rowsPerSec = Infinity, readMs = 0, writeDelayMs = 0, guarded = true }) {
  const m = map[table];
  const keys = source.keys(table);
  const per = Math.ceil(keys.length / workers);
  const pacer = new Pacer(timers, rowsPerSec);
  const stats = { rows: keys.length, workers, durationMs: 0, applied: 0, stale: 0, duplicate: 0, deadLettered: 0 };
  const t0 = timers.now();
  await Promise.all(Array.from({ length: workers }, async (_, w) => {
    const range = keys.slice(w * per, (w + 1) * per);
    for (let i = 0; i < range.length; i += chunk) {
      const part = range.slice(i, i + chunk);
      await pacer.take(part.length);
      if (readMs > 0) await timers.sleep(readMs);
      const rows = part.map((k) => [k, source.get(table, k)]);
      if (writeDelayMs > 0) await timers.sleep(writeDelayMs);
      for (const [k, rec] of rows) {
        let value;
        try {
          value = m.toDomain(rec.value);
        } catch (err) {
          if (!(err instanceof AclError)) throw err;
          stats.deadLettered++;
          continue;
        }
        if (guarded) stats[target.upsertIfNewer(m.target, m.key(k), value, rec.version, 'backfill')]++;
        else {
          target.put(m.target, m.key(k), value, { origin: 'backfill', sourceVersion: rec.version });
          stats.applied++;
        }
      }
    }
  }));
  stats.durationMs = timers.now() - t0;
  return stats;
}

/**
 * The alternative to CDC: the monolith writes its own table, then writes
 * the new store itself. Two writes with no transaction across them, so a
 * crash or timeout between them loses the second, and two concurrent
 * requests can apply their second writes in the opposite order.
 */
export class DualWriter {
  /**
   * @param {object} o
   * @param {import('./store.js').ChangeLogStore} o.legacy
   * @param {import('./store.js').ChangeLogStore} o.target
   * @param {object} o.timers
   * @param {() => number} o.rand
   * @param {number} [o.failRate=0.02] share of second writes that never happen
   * @param {[number, number]} [o.gapMs=[0, 20]] delay between the two writes
   * @param {object} [o.map]
   */
  constructor({ legacy, target, timers, rand, failRate = 0.02, gapMs = [0, 20], map = mappings() }) {
    Object.assign(this, { legacy, target, timers, rand, failRate, gapMs, map });
    this.stats = { writes: 0, secondWritesLost: 0 };
  }

  /** @param {string} table legacy table @param {string} key @param {object} row */
  async write(table, key, row) {
    this.legacy.put(table, key, row);
    this.stats.writes++;
    await this.timers.sleep(this.gapMs[0] + this.rand() * (this.gapMs[1] - this.gapMs[0]));
    if (this.rand() < this.failRate) {
      this.stats.secondWritesLost++;
      return;
    }
    const m = this.map[table];
    this.target.put(m.target, m.key(key), m.toDomain(row), { origin: 'dual' });
  }
}

/** The value the new store should hold for a legacy record (through the ACL), as canonical text. */
const expected = (m, rec) => {
  try {
    return canonical(m.toDomain(rec.value));
  } catch {
    return '<untranslatable>';
  }
};

/**
 * Compares a legacy table with its new table by checksums per key range,
 * like pt-table-checksum: both sides hash the rows of each range (the
 * legacy side through the ACL), only differing ranges are bisected, and
 * only the small leaves are compared row by row.
 * @param {object} o
 * @param {import('./store.js').ChangeLogStore} o.source
 * @param {import('./store.js').ChangeLogStore} o.target
 * @param {string} o.table legacy table
 * @param {object} [o.map]
 * @param {number} [o.ranges=16]
 * @param {number} [o.leaf=8] range size at which bisection compares rows
 * @returns {{rows: number, ranges: number, mismatchedRanges: string[], keys: string[], missing: string[], extra: string[], rowsHashed: number, rowsCompared: number}}
 */
export function verifyChecksums({ source, target, table, map = mappings(), ranges = 16, leaf = 8 }) {
  const m = map[table];
  // One sorted list of target keys covering both sides (keys only in the target are "extra").
  const src = new Map(source.keys(table).map((k) => [m.key(k), k]));
  const all = [...new Set([...src.keys(), ...target.keys(m.target)])].sort();
  let rowsHashed = 0;
  let rowsCompared = 0;
  const side = (keys, which) => {
    let h = 0x9e3779b9;
    for (const k of keys) {
      rowsHashed++;
      let v;
      if (which === 'source') {
        const rec = src.has(k) ? source.get(table, src.get(k)) : undefined;
        v = rec ? expected(m, rec) : '<none>';
      } else {
        const rec = target.get(m.target, k);
        v = rec ? canonical(rec.value) : '<none>';
      }
      h = hash32(`${h}|${k}|${v}`);
    }
    return h;
  };
  const found = [];
  const mismatchedRanges = [];
  const bisect = (keys) => {
    if (side(keys, 'source') === side(keys, 'target')) return;
    if (keys.length <= leaf) {
      for (const k of keys) {
        rowsCompared++;
        const a = src.has(k) ? expected(m, source.get(table, src.get(k))) : '<none>';
        const recB = target.get(m.target, k);
        const b = recB ? canonical(recB.value) : '<none>';
        if (a !== b) found.push(k);
      }
      return;
    }
    const mid = keys.length >> 1;
    bisect(keys.slice(0, mid));
    bisect(keys.slice(mid));
  };
  const per = Math.ceil(all.length / ranges) || 1;
  for (let i = 0; i < all.length; i += per) {
    const keys = all.slice(i, i + per);
    if (side(keys, 'source') !== side(keys, 'target')) {
      mismatchedRanges.push(`${keys[0]}..${keys[keys.length - 1]}`);
      bisect(keys);
    }
  }
  return {
    rows: all.length,
    ranges: Math.ceil(all.length / per),
    mismatchedRanges,
    keys: found,
    missing: found.filter((k) => !target.get(m.target, k)),
    extra: found.filter((k) => !src.has(k)),
    rowsHashed,
    rowsCompared,
  };
}

/**
 * Re-copies keys found by verifyChecksums from the source (forced: a
 * record with the right source version but a wrong value, from an ACL bug
 * or a lost dual write, is overwritten too). A row the ACL cannot translate
 * is skipped, so one poison row does not keep the others damaged.
 * @returns {number} keys repaired
 */
export function repair({ source, target, table, keys, map = mappings() }) {
  const m = map[table];
  const back = new Map(source.keys(table).map((k) => [m.key(k), k]));
  let n = 0;
  for (const k of keys) {
    const rec = back.has(k) ? source.get(table, back.get(k)) : undefined;
    if (!rec) continue;
    let value;
    try {
      value = m.toDomain(rec.value);
    } catch (err) {
      if (!(err instanceof AclError)) throw err;
      continue;
    }
    target.put(m.target, k, value, { origin: 'backfill', sourceVersion: rec.version });
    n++;
  }
  return n;
}

/**
 * Keys whose new copy is behind the legacy record (data drift between the
 * stores), counted from versions only (cheap enough to sample every second).
 * @returns {number}
 */
export function driftKeys({ source, target, table, map = mappings() }) {
  const m = map[table];
  let n = 0;
  for (const [k, s] of source.records(table)) {
    if (REPLICATED.includes(s.origin)) continue;
    const t = target.peek(m.target, m.key(k));
    if (!t || t.sourceVersion < s.version) n++;
  }
  return n;
}
