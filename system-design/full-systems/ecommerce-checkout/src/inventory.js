/**
 * Inventory: stock per sku and warehouse, reservations with a TTL, and
 * hot items split into buckets.
 *
 * Data model (one record per bucket, partitioned by `sku:warehouse:bucket`):
 *
 *   stock:{sku}:{wh}:b{i}  {available, committed, initial,
 *                           holds: {resKey: {qty, exp}},   soft reservations
 *                           done:  {resKey: 'committed'|'released'|'expired'}}
 *
 * The holds live in the same record as the counter they draw from, so
 * "take 1 unit and remember who took it" is one atomic update on one
 * partition. Conservation holds at all times:
 * available + held + committed = initial, and committed <= initial.
 *
 * - **soft reserve** at checkout start: a hold with an expiry (TTL); an
 *   abandoned checkout's units come back by themselves when it expires.
 * - **hard commit** on payment: the hold becomes committed stock.
 *   Committing a hold that already expired tries to take the units again
 *   (if they were not sold meanwhile) and fails otherwise, so the
 *   checkout voids its authorization instead of overselling.
 * - **buckets**: a flash-sale item's stock is split over N bucket records
 *   placed on N different partitions, so the hot counter is N counters
 *   on N shards. A checkout starts at the bucket chosen by the hash of its
 *   reservation key and probes the others when that one is empty (without
 *   probing it would report "sold out" while other buckets still have
 *   units).
 * - **split shipment**: the planner prefers the nearest warehouse that
 *   can ship the whole order, else it takes each line from the nearest
 *   warehouses that have it, splitting a line if needed.
 *
 * `mode: 'naive'` is the bug kept for comparison: no reservation; check
 * the stock when the checkout starts, and at payment read the counter,
 * check it and write it back minus the order as two separate operations
 * (check-then-decrement). Concurrent payments overwrite each other's
 * decrement, so under concurrency the item is oversold.
 * @module inventory
 *
 * Author: Animesh Kumar Dubey
 */

import { REGIONS, WAREHOUSES } from './catalog.js';
import { hash32 } from './hash.js';
import { parallel, untilDone } from './store.js';

export class Inventory {
  /**
   * @param {object} o
   * @param {import('./store.js').PartitionedStore} o.store
   * @param {{now(): number, after(ms: number, fn: Function): any}} o.clock
   * @param {number} [o.ttlMs] reservation TTL (Infinity: holds never expire, the leak)
   * @param {'holds'|'naive'} [o.mode]
   * @param {boolean} [o.probe] look in the other buckets when the first is empty
   */
  constructor({ store, clock, ttlMs = 15 * 60_000, mode = 'holds', probe = true }) {
    Object.assign(this, { store, clock, ttlMs, mode, probe });
    this.dir = new Map(); // `${sku}:${wh}` -> bucket keys
    this.emptyUntil = new Map(); // bucket key -> time before which it is skipped
    this.stats = { holds: 0, holdFailures: 0, probes: 0, commits: 0, lateCommits: 0, commitFailures: 0, releases: 0, expired: 0, expiredUnits: 0, uncommits: 0 };
    this.expireListeners = [];
    this.soldUnits = new Map(); // sku -> units sold
  }

  /** `fn(sku, units)` when expired holds return units. */
  onExpire(fn) {
    this.expireListeners.push(fn);
  }

  /**
   * Puts `units` of `sku` in warehouse `wh`, split over `buckets` records
   * that land on distinct partitions where possible.
   */
  stock(sku, wh, units, buckets = 1) {
    const keys = [];
    const used = new Set();
    for (let b = 0; b < buckets; b++) {
      let key = `stock:${sku}:${wh}:b${b}`;
      // Salt the key until it lands on a partition no other bucket uses
      // (bucket placement), as long as there are free partitions.
      for (let salt = 1; used.has(this.store.partitionOf(key).id) && used.size < this.store.parts.length && salt < 500; salt++) key = `stock:${sku}:${wh}:b${b}.${salt}`;
      used.add(this.store.partitionOf(key).id);
      keys.push(key);
    }
    const per = Math.floor(units / buckets);
    keys.forEach((key, i) => {
      const n = per + (i < units - per * buckets ? 1 : 0);
      this.store.seed(key, { sku, wh, initial: n, available: n, committed: 0, holds: {}, done: {}, nextExp: Infinity });
    });
    this.dir.set(`${sku}:${wh}`, keys);
    return keys;
  }

  /** @returns {string[]} bucket keys of `sku` in `wh` */
  buckets(sku, wh) {
    return this.dir.get(`${sku}:${wh}`) ?? [];
  }

  /** Units available per warehouse right now (a planning view, not a promise). */
  availability(sku) {
    const out = {};
    for (const wh of WAREHOUSES) {
      let n = 0;
      for (const k of this.buckets(sku, wh)) n += this.store.raw(k)?.value.available ?? 0;
      out[wh] = n;
    }
    return out;
  }

  /**
   * Splits an order into shipments.
   * @param {{sku: string, qty: number}[]} lines
   * @param {string} region
   * @returns {{shipments: {wh: string, lines: {sku: string, qty: number}[]}[]}|{error: string, sku: string}}
   */
  plan(lines, region) {
    const near = REGIONS[region].near;
    const avail = new Map(lines.map((l) => [l.sku, this.availability(l.sku)]));
    const whole = near.find((wh) => lines.every((l) => avail.get(l.sku)[wh] >= l.qty));
    if (whole) return { shipments: [{ wh: whole, lines: lines.map((l) => ({ sku: l.sku, qty: l.qty })) }] };
    const by = new Map();
    for (const l of lines) {
      let left = l.qty;
      for (const wh of near) {
        const take = Math.min(left, avail.get(l.sku)[wh]);
        if (take <= 0) continue;
        if (!by.has(wh)) by.set(wh, []);
        by.get(wh).push({ sku: l.sku, qty: take });
        left -= take;
        if (left === 0) break;
      }
      if (left > 0) return { error: 'OUT_OF_STOCK', sku: l.sku };
    }
    return { shipments: near.filter((wh) => by.has(wh)).map((wh) => ({ wh, lines: by.get(wh) })) };
  }

  /** Returns expired holds of one bucket record to `available` (inside an update). */
  #expire(v, now) {
    if (now < v.nextExp) return;
    let next = Infinity;
    for (const [k, h] of Object.entries(v.holds)) {
      if (h.exp <= now) {
        v.available += h.qty;
        v.done[k] = 'expired';
        delete v.holds[k];
        this.stats.expired++;
        this.stats.expiredUnits += h.qty;
        for (const l of this.expireListeners) l(v.sku, h.qty);
      } else if (h.exp < next) next = h.exp;
    }
    v.nextExp = next;
  }

  /** One hold on one bucket: `cb(err, took)`. */
  #holdBucket(key, resKey, qty, cb) {
    const ttl = this.ttlMs;
    this.store.update(key, (cur, now) => {
      const v = cur.value;
      this.#expire(v, now);
      if (v.holds[resKey] || v.done[resKey] === 'committed') return { result: true };
      if (v.available < qty) return { result: false };
      v.available -= qty;
      const exp = now + ttl;
      v.holds[resKey] = { qty, exp };
      if (exp < v.nextExp) v.nextExp = exp;
      return { set: v, result: true };
    }, cb);
  }

  /** Holds `qty` of a line, probing buckets in an order picked by the reservation key. */
  #holdLine(resKey, sku, wh, qty, cb) {
    const keys = this.buckets(sku, wh);
    if (keys.length === 0) return cb(null, null);
    const start = hash32(resKey) % keys.length;
    const order = keys.map((_, i) => keys[(start + i) % keys.length]);
    const now = this.clock.now();
    const tryAt = (i, tried) => {
      if (i >= order.length || (tried > 0 && !this.probe)) {
        this.stats.holdFailures++;
        return cb(null, null);
      }
      const key = order[i];
      // Skip a bucket seen empty in the last second (unless it is the last one).
      if (this.probe && (this.emptyUntil.get(key) ?? 0) > now && i < order.length - 1) return tryAt(i + 1, tried);
      if (tried > 0) this.stats.probes++;
      this.#holdBucket(key, resKey, qty, (err, ok) => {
        if (err) return cb(err);
        if (ok) {
          this.stats.holds++;
          return cb(null, { key, sku, wh, qty });
        }
        this.emptyUntil.set(key, this.clock.now() + 1000);
        tryAt(i + 1, tried + 1);
      });
    };
    tryAt(0, 0);
  }

  /**
   * Soft reservation of every line of every shipment, all or nothing.
   * @param {string} resKey reservation (and idempotency) key
   * @param {{wh: string, lines: {sku: string, qty: number}[]}[]} shipments
   * @param {(err: Error|null, r?: {ok: boolean, holds?: object[], sku?: string}) => void} cb
   */
  reserve(resKey, shipments, cb) {
    const wanted = shipments.flatMap((s) => s.lines.map((l) => ({ ...l, wh: s.wh })));
    if (this.mode === 'naive') {
      // The naive design reserves nothing; it checks and decrements at payment.
      cb(null, { ok: true, holds: wanted.map((w) => ({ key: this.buckets(w.sku, w.wh)[0], sku: w.sku, wh: w.wh, qty: w.qty })) });
      return;
    }
    parallel(wanted.map((w) => (done) => this.#holdLine(resKey, w.sku, w.wh, w.qty, done)), (err, holds) => {
      const got = holds.filter((h) => h && !h.err);
      const missing = wanted.find((_, i) => !holds[i] || holds[i].err);
      if (!err && !missing) return cb(null, { ok: true, holds: got });
      // All or nothing: give back what this attempt took.
      this.release(resKey, got, () => (err ? cb(err) : cb(null, { ok: false, sku: missing.sku })));
    });
  }

  /**
   * Hard commit on payment, all or nothing. A hold that expired is taken
   * again if the units are still there; otherwise `{ok: false}` (the
   * caller voids). A hold that was given back is not: its checkout failed,
   * and only an orchestrator that slept through that would still commit.
   * In naive mode this is the unchecked decrement.
   */
  commit(resKey, holds, cb) {
    if (this.mode === 'naive') return this.#naiveDecrement(holds, cb);
    parallel(holds.map((h) => (done) => this.store.update(h.key, (cur, now) => {
      const v = cur.value;
      this.#expire(v, now);
      if (v.done[resKey] === 'committed') return { result: 'replay' };
      if (v.holds[resKey]) {
        v.committed += v.holds[resKey].qty;
        delete v.holds[resKey];
        v.done[resKey] = 'committed';
        return { set: v, result: 'ok' };
      }
      if (v.done[resKey] !== 'released' && v.available >= h.qty) {
        v.available -= h.qty;
        v.committed += h.qty;
        v.done[resKey] = 'committed';
        return { set: v, result: 'late' };
      }
      return { result: 'gone' };
    }, done)), (err, rs) => {
      const late = rs.filter((r) => r === 'late').length;
      const gone = rs.filter((r) => r === 'gone').length;
      this.stats.lateCommits += late;
      holds.forEach((h, i) => {
        if (rs[i] === 'ok' || rs[i] === 'late') this.#sold(h.sku, h.qty);
      });
      if (gone || err) {
        this.stats.commitFailures++;
        // Undo the lines that did commit, so nothing is half sold (also
        // when another line's partition answered BUSY).
        const committed = holds.filter((_, i) => rs[i] === 'ok' || rs[i] === 'late' || rs[i] === 'replay');
        return this.uncommit(resKey, committed, () => (err ? cb(err) : cb(null, { ok: false })));
      }
      this.stats.commits++;
      cb(null, { ok: true, late });
    });
  }

  /**
   * The naive design: the stock was checked when the checkout started;
   * at payment it is checked again and decremented, but as a read and
   * then a separate write of what was read minus the order (no version
   * check, no `WHERE available >= 1`). Two payments that read the same
   * value both write `value - 1`: one sale is lost from the counter and
   * the unit is sold twice. Under a stampede that is a lot of units.
   */
  #naiveDecrement(holds, cb) {
    parallel(holds.map((h) => (done) => this.store.get(h.key, (err, rec) => {
      if (err) return done(err);
      const v = rec.value;
      if (v.available < h.qty) return done(null, 'gone');
      v.available -= h.qty;
      v.committed += h.qty;
      this.store.put(h.key, v, (e) => done(e, e ? undefined : 'ok'));
    })), (err, rs) => {
      if (err) return cb(err);
      holds.forEach((h, i) => {
        if (rs[i] === 'ok') this.#sold(h.sku, h.qty);
      });
      if (rs.includes('gone')) {
        // No compensation for the lines that were written: the naive
        // design has none (the caller does not void either).
        this.stats.commitFailures++;
        return cb(null, { ok: false });
      }
      this.stats.commits++;
      cb(null, { ok: true, late: 0 });
    });
  }

  /** Units actually sold, counted per successful commit (not read from the counters, which the naive design corrupts). */
  #sold(sku, qty) {
    this.soldUnits.set(sku, (this.soldUnits.get(sku) ?? 0) + qty);
  }

  /** Gives holds back (checkout failed or cancelled). Idempotent; a BUSY partition is asked again until it answers. */
  release(resKey, holds, cb) {
    if (this.mode === 'naive') return cb(null, true);
    parallel(holds.map((h) => (done) => untilDone(this.clock, (k) => this.store.update(h.key, (cur, now) => {
      const v = cur.value;
      this.#expire(v, now);
      const hold = v.holds[resKey];
      if (!hold) return { result: false };
      v.available += hold.qty;
      delete v.holds[resKey];
      v.done[resKey] = 'released';
      return { set: v, result: true };
    }, k), done)), (_, rs) => {
      this.stats.releases += rs.filter((r) => r === true).length;
      this.#forgetEmpty(holds);
      cb(null, true);
    });
  }

  /**
   * Puts committed units back (compensation after commit). Idempotent, and
   * repeated until every partition answered: a unit left committed without
   * an order would never be sold. `cb(null, undone)`: false if there was
   * nothing to undo.
   */
  uncommit(resKey, holds, cb) {
    parallel(holds.map((h) => (done) => untilDone(this.clock, (k) => this.store.update(h.key, (cur) => {
      const v = cur.value;
      if (this.mode !== 'naive') {
        if (v.done[resKey] !== 'committed') return { result: false };
        v.done[resKey] = 'released';
      }
      v.committed -= h.qty;
      v.available += h.qty;
      return { set: v, result: true };
    }, k), done)), (_, rs) => {
      const undone = rs.filter((r) => r === true).length;
      this.stats.uncommits += undone;
      holds.forEach((h, i) => {
        if (rs[i] === true) this.#sold(h.sku, -h.qty);
      });
      this.#forgetEmpty(holds);
      cb(null, undone > 0);
    });
  }

  #forgetEmpty(holds) {
    for (const h of holds) this.emptyUntil.delete(h.key);
  }

  /**
   * The expiry sweeper: returns every expired hold to its bucket. Runs
   * every few seconds; buckets also expire lazily on every operation.
   */
  sweep() {
    const now = this.clock.now();
    for (const keys of this.dir.values()) {
      for (const k of keys) {
        const rec = this.store.raw(k);
        if (rec) this.#expire(rec.value, now);
      }
    }
  }

  /**
   * Totals of one sku over every warehouse and bucket.
   * @returns {{initial: number, available: number, held: number, committed: number, oversold: number}}
   */
  totals(sku) {
    const t = { initial: 0, available: 0, held: 0, committed: 0, sold: this.soldUnits.get(sku) ?? 0, oversold: 0 };
    for (const [k, keys] of this.dir) {
      if (!k.startsWith(`${sku}:`)) continue;
      for (const key of keys) {
        const v = this.store.raw(key).value;
        t.initial += v.initial;
        t.available += v.available;
        t.committed += v.committed;
        for (const h of Object.values(v.holds)) t.held += h.qty;
      }
    }
    t.oversold = Math.max(0, t.sold - t.initial);
    return t;
  }

  /** Totals over every sku. */
  allTotals() {
    const t = { initial: 0, available: 0, held: 0, committed: 0, sold: 0, oversold: 0 };
    const skus = new Set([...this.dir.keys()].map((k) => k.split(':')[0]));
    for (const sku of skus) {
      const s = this.totals(sku);
      for (const f of Object.keys(t)) t[f] += s[f];
    }
    return t;
  }
}
