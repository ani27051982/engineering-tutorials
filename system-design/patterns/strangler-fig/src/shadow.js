/**
 * Shadow traffic (a dark launch): a copy of a request that legacy served
 * goes to the new service as well, its answer is compared with legacy's,
 * and the user only ever gets legacy's answer.
 *
 * Four rules keep shadowing safe and its numbers honest:
 *
 * 1. Off the critical path. The facade answers the user first; the mirror
 *    is sent afterwards (shadowSync in the facade shows what happens if not).
 * 2. Bounded. At most maxInFlight mirrors at once; beyond that a mirror is
 *    dropped and counted, so a slow new service cannot pile up memory or
 *    sockets in the facade.
 * 3. No side effects. Reads are mirrored as they are. Writes are mirrored
 *    only in 'dry-run' mode, marked `X-Shadow: dry-run`, so the new service
 *    computes its answer without writing or charging; 'off' skips them;
 *    'unsafe' mirrors them unmarked, which is the double-charge bug.
 * 4. Lag is not a mismatch. If the new store has not yet applied the
 *    legacy write the answer is based on (X-Applied-Lsn < X-Record-Lsn;
 *    for a mirrored write, the version that write started from),
 *    the difference is replication lag, counted apart. The same holds when
 *    a write lands between the two reads and the new store is already
 *    ahead (X-Source-Version > X-Record-Version).
 * @module shadow
 *
 * @author Animesh Kumar Dubey
 */

import { DEFAULT_RULES, compareResponses } from './diff.js';
import { routeByName } from './routes.js';

/**
 * True when the two answers describe different versions of the record, so
 * a difference is not a bug: either the new store has not applied the
 * change legacy served yet (replication lag), or a write landed between the
 * legacy read and the shadow read and the new store is already ahead.
 * @param {object} legacyRes carries x-record-lsn and x-record-version
 * @param {object} fresh carries x-applied-lsn and x-source-version
 */
export function readDifferentVersions(legacyRes, fresh) {
  const behind = Number(fresh.headers?.['x-applied-lsn'] ?? Infinity) < Number(legacyRes.headers?.['x-record-lsn'] ?? 0);
  const ahead = Number(fresh.headers?.['x-source-version'] ?? 0) > Number(legacyRes.headers?.['x-record-version'] ?? Infinity);
  return behind || ahead;
}

export const RESULTS = Object.freeze(['match', 'mismatch', 'lag', 'error', 'dropped', 'skipped_write']);

export class Shadower {
  /**
   * @param {object} o
   * @param {(target: string, group: string) => {send: Function}} o.backendFor
   * @param {object} o.timers
   * @param {Record<string, object>} [o.rules] diff rules per route
   * @param {number} [o.maxInFlight=32]
   * @param {number} [o.timeoutMs=1000]
   * @param {'off'|'dry-run'|'unsafe'} [o.writes='dry-run']
   * @param {object} [o.metrics] from facadeMetrics()
   * @param {number} [o.keepSamples=20] recent mismatches kept for GET /admin/shadow
   */
  constructor({ backendFor, timers, rules = DEFAULT_RULES, maxInFlight = 32, timeoutMs = 1000, writes = 'dry-run', metrics = null, keepSamples = 20 }) {
    Object.assign(this, { backendFor, timers, rules, maxInFlight, timeoutMs, writes, metrics, keepSamples });
    this.inFlight = 0;
    this.stats = new Map();
    this.samples = [];
  }

  /** @param {string} route @returns {object} counters for one route */
  statsOf(route) {
    let s = this.stats.get(route);
    if (!s) {
      s = { mirrored: 0, match: 0, mismatch: 0, lag: 0, error: 0, dropped: 0, skipped_write: 0, byPath: {} };
      this.stats.set(route, s);
    }
    return s;
  }

  /**
   * Mismatches over compared answers (lag, errors and drops left out: watch
   * the errors too, a service that never answers has a ratio of 0).
   * @param {string|null} [route] null for all routes
   */
  mismatchRatio(route = null) {
    const list = route === null ? [...this.stats.values()] : [this.statsOf(route)];
    const mm = list.reduce((t, s) => t + s.mismatch, 0);
    const compared = mm + list.reduce((t, s) => t + s.match, 0);
    return compared === 0 ? 0 : mm / compared;
  }

  #count(route, result) {
    this.statsOf(route)[result]++;
    this.metrics?.shadow.inc({ route, result });
  }

  /**
   * Mirrors one request. Never rejects: every outcome is counted.
   * @param {{route: string, req: object, legacyRes: object, target: 'new'|'candidate', appliedLsn?: number}} m
   * @returns {Promise<string>} the result
   */
  async mirror({ route, req, legacyRes, target }) {
    const r = routeByName(route);
    if (r.write && this.writes === 'off') {
      this.#count(route, 'skipped_write');
      return 'skipped_write';
    }
    if (this.inFlight >= this.maxInFlight) {
      this.#count(route, 'dropped');
      return 'dropped';
    }
    this.inFlight++;
    this.statsOf(route).mirrored++;
    const headers = { ...req.headers, 'x-shadow-of': req.headers['x-request-id'] ?? '' };
    // Unsafe mode is the bug: a write goes out unmarked and really happens.
    if (!r.write || this.writes === 'dry-run') headers['x-shadow'] = 'dry-run';
    let result;
    try {
      const fresh = await this.backendFor(target, r.group).send({ ...req, headers }, { timeoutMs: this.timeoutMs });
      const cmp = compareResponses(legacyRes, fresh, this.rules[route]);
      if (cmp.match) result = 'match';
      else if (readDifferentVersions(legacyRes, fresh)) result = 'lag';
      else {
        result = 'mismatch';
        const s = this.statsOf(route);
        const where = cmp.diffs[0].path.replace(/\.\d+(?=\.|$)/g, '.*');
        s.byPath[where] = (s.byPath[where] ?? 0) + 1;
        this.samples.push({ route, path: req.path, requestId: req.headers['x-request-id'], diffs: cmp.diffs.slice(0, 5) });
        if (this.samples.length > this.keepSamples) this.samples.shift();
      }
    } catch {
      result = 'error';
    } finally {
      this.inFlight--;
    }
    this.#count(route, result);
    return result;
  }

  /** @returns {object} a report for GET /admin/shadow and the scenarios */
  report() {
    const routes = {};
    for (const [route, s] of [...this.stats].sort()) routes[route] = { ...s, byPath: { ...s.byPath }, mismatchRatio: Math.round(this.mismatchRatio(route) * 10_000) / 10_000 };
    return { writes: this.writes, maxInFlight: this.maxInFlight, inFlight: this.inFlight, routes, samples: this.samples };
  }
}
