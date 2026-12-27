/**
 * The usage meter: what every unit really asked for, hour by hour, and minute by minute for the last few minutes. The
 * servers report each request and, now and then, the things that have a level and not a rate (memory, disk,
 * connections). Everything that is planned starts here, and so does a bill that matches the cost.
 *
 * Requests that a limit has refused are counted as well. Otherwise a customer who is held back looks as small as the
 * limit, is never moved, and is held back for ever.
 * @module usage
 *
 * @author Animesh Kumar Dubey
 */

/** Hours that are kept: two weeks, so that every weekday is in there twice. */
export const HOURS_KEPT = 14 * 24;
/** Minutes that are kept for the quick look. */
const MINUTES_KEPT = 10;

const fresh = () => ({ cpuMs: 0, requests: 0, refused: 0, memory: 0, disk: 0, connections: 0, branches: new Map() });

/** The row of a time slot, made when it is needed; old ones are dropped. */
function slot(rows, n, keep) {
  if (!rows.has(n)) {
    rows.set(n, fresh());
    for (const old of rows.keys()) if (old <= n - keep) rows.delete(old);
  }
  return rows.get(n);
}

/** Work that was done, plus the work of refused requests, taken to be like the others. */
const wanted = (row) => row.cpuMs * (1 + row.refused / Math.max(1, row.requests));

/** Rows per unit, in memory. */
export class UsageMeter {
  /** @param {{hourMs?: number, minuteMs?: number}} [o] both can be shorter, for a demonstration */
  constructor({ hourMs = 3_600_000, minuteMs = 60_000 } = {}) {
    Object.assign(this, { hourMs, minuteMs });
    this.units = new Map(); // unit -> {hours, minutes}: Map(number of the slot -> row)
  }

  #rows(unit, now) {
    if (!this.units.has(unit)) this.units.set(unit, { hours: new Map(), minutes: new Map() });
    const { hours, minutes } = this.units.get(unit);
    return [slot(hours, Math.floor(now / this.hourMs), HOURS_KEPT), slot(minutes, Math.floor(now / this.minuteMs), MINUTES_KEPT)];
  }

  /** A request has been worked on. @param {string} unit @param {{cpuMs: number, branch?: string|null}} r @param {number} now */
  request(unit, { cpuMs, branch = null }, now) {
    for (const row of this.#rows(unit, now)) {
      row.cpuMs += cpuMs;
      row.requests++;
      if (branch !== null) row.branches.set(branch, (row.branches.get(branch) ?? 0) + cpuMs);
    }
  }

  /** A limit has refused a request. @param {string} unit @param {number} now @param {number} [part] of it, when a customer has several units */
  refused(unit, now, part = 1) {
    for (const row of this.#rows(unit, now)) row.refused += part;
  }

  /**
   * The other three, or those of them that somebody can measure. The highest level of the hour is kept: a shortage of
   * these cannot be made up for later.
   */
  level(unit, levels, now) {
    const [row] = this.#rows(unit, now);
    for (const [r, value] of Object.entries(levels)) row[r] = Math.max(row[r], value);
  }

  /**
   * The hours of a unit, oldest first, as resource vectors. An hour without a request is in the list, with zero:
   * leaving it out would make a customer look busier than they are.
   * @param {string} unit @param {number} now @returns {object[]}
   */
  hours(unit, now) {
    const rows = this.units.get(unit)?.hours ?? new Map();
    const out = [];
    let [memory, disk] = [0, 0]; // a level stays until somebody reports another one
    for (let h = Math.min(...rows.keys()); h <= Math.floor(now / this.hourMs); h++) {
      const row = rows.get(h) ?? fresh();
      memory = row.memory || memory;
      disk = row.disk || disk;
      out.push({ cpu: wanted(row) / this.hourMs, memory, disk, connections: row.connections });
    }
    return out;
  }

  /** Cores asked for in the last few complete minutes. @param {string} unit @param {number} now @param {number} [minutes] */
  recentCpu(unit, now, minutes = 3) {
    const rows = this.units.get(unit)?.minutes;
    const current = Math.floor(now / this.minuteMs);
    let sum = 0;
    for (let m = current - minutes; m < current; m++) sum += rows?.has(m) ? wanted(rows.get(m)) : 0;
    return sum / (minutes * this.minuteMs);
  }

  /** How the work of the last day is spread over the branches: shares that add up to 1. @returns {Record<string, number>} */
  branchShares(unit, now) {
    const sums = new Map();
    for (const [h, row] of this.units.get(unit)?.hours ?? []) {
      if (h > Math.floor(now / this.hourMs) - 24) for (const [b, ms] of row.branches) sums.set(b, (sums.get(b) ?? 0) + ms);
    }
    const all = [...sums.values()].reduce((a, b) => a + b, 0);
    return Object.fromEntries([...sums].sort(([a], [b]) => (a < b ? -1 : 1)).map(([b, ms]) => [b, ms / all]));
  }

  /** A customer has left, or was split. @param {string} unit */
  forget(unit) {
    this.units.delete(unit);
  }
}
