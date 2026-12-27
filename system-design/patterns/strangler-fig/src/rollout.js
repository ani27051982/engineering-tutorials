/**
 * Staged rollout with automatic rollback.
 *
 * A RolloutController moves one route (or route group) through canary stages
 * (1% -> 10% -> 50% -> 100% of users) on a schedule, and rolls it back to
 * legacy by itself when the new backend burns its error budget too fast.
 *
 * Burn rate = error rate / (1 - SLO). With a 99.9% SLO, a 1.44% error rate
 * is a burn rate of 14.4: at that pace a 30-day budget is gone in about
 * two days. The alert fires only when BOTH a long and a short window burn
 * above the threshold (the multiwindow rule from the Google SRE workbook):
 * the long window proves it is not a blip, the short one proves it is
 * still happening. Real windows are 1 h and 5 min; the simulation scales
 * them down 12 times (5 min and 25 s) to fit a 20-minute rollout.
 *
 * A canary at 1% sees few requests, so the controller also requires a
 * minimum number of requests in the long window before it trusts a ratio.
 * @module rollout
 *
 * @author Animesh Kumar Dubey
 */

/** Requests and errors per second of the new backend on some routes. */
export class BurnRateMonitor {
  /**
   * @param {object} o
   * @param {object} o.timers
   * @param {string[]} o.routes which routes to watch
   * @param {number} [o.slo=0.999]
   * @param {number} [o.longMs=300_000]
   * @param {number} [o.shortMs=25_000]
   */
  constructor({ timers, routes, slo = 0.999, longMs = 300_000, shortMs = 25_000 }) {
    Object.assign(this, { timers, routes: new Set(routes), slo, longMs, shortMs });
    this.buckets = new Map(); // second -> [total, errors]
  }

  /** A facade observer: counts requests the new backend answered. */
  record(e) {
    if (e.backend !== 'new' || !this.routes.has(e.route)) return;
    const s = Math.floor(e.at / 1000);
    let b = this.buckets.get(s);
    if (!b) {
      b = [0, 0];
      this.buckets.set(s, b);
      // Forget seconds older than the long window.
      for (const k of this.buckets.keys()) {
        if (k < s - this.longMs / 1000 - 1) this.buckets.delete(k);
        else break;
      }
    }
    b[0]++;
    if (e.failure) b[1]++;
  }

  /** @param {number} windowMs @returns {{total: number, errors: number, errorRate: number, burnRate: number}} */
  window(windowMs) {
    const now = this.timers.now() / 1000;
    let total = 0;
    let errors = 0;
    for (const [s, [t, e]] of this.buckets) {
      if (s > now - windowMs / 1000) {
        total += t;
        errors += e;
      }
    }
    const errorRate = total === 0 ? 0 : errors / total;
    return { total, errors, errorRate, burnRate: errorRate / (1 - this.slo) };
  }
}

/**
 * The gate before a new version leaves shadow mode. A mirror that failed
 * (`errors`: timeout, connection refused) counts against it like a mismatch,
 * and too few answers prove nothing: a candidate that never answers must
 * not pass with "0 mismatches".
 * @param {{compared: number, mismatches: number, errors: number}} seen counts since the soak began
 * @param {{maxBad?: number, minCompared?: number}} [limits]
 * @returns {boolean} true to promote
 */
export function shadowGate({ compared, mismatches, errors }, { maxBad = 0.01, minCompared = 100 } = {}) {
  return compared >= minCompared && (mismatches + errors) / (compared + errors) <= maxBad;
}

export class RolloutController {
  /**
   * @param {object} o
   * @param {import('./rules.js').RuleStore} o.rules
   * @param {string} o.scope a route ('orders_get') or a group ('orders')
   * @param {object} o.timers
   * @param {BurnRateMonitor} o.monitor
   * @param {number[]} [o.stages=[1, 10, 50, 100]]
   * @param {number} [o.stageMs=300_000]
   * @param {boolean} [o.autoRollback=true]
   * @param {number} [o.burnRateThreshold=14.4]
   * @param {number} [o.minRequests=20]
   * @param {number} [o.evalEveryMs=5000]
   * @param {object} [o.metrics] facade metrics (rollbacks counter)
   */
  constructor({ rules, scope, timers, monitor, stages = [1, 10, 50, 100], stageMs = 300_000, autoRollback = true, burnRateThreshold = 14.4, minRequests = 20, evalEveryMs = 5000, metrics = null }) {
    Object.assign(this, { rules, scope, timers, monitor, stages, stageMs, autoRollback, burnRateThreshold, minRequests, evalEveryMs, metrics });
    this.stage = -1;
    this.state = 'idle';
    this.events = [];
    this.peakBurn = 0;
    this.timersHeld = [];
  }

  #event(action, details = {}) {
    this.events.push({ atMs: this.timers.now(), action, percent: this.stage >= 0 ? this.stages[this.stage] : 0, ...details });
  }

  /** Starts stage 0 now; later stages every stageMs while healthy. */
  start() {
    this.state = 'rolling';
    this.#enter(0);
    const tick = () => {
      if (this.state !== 'rolling') return;
      this.evaluate();
      if (this.state === 'rolling') this.timersHeld.push(this.timers.setTimeout(tick, this.evalEveryMs));
    };
    this.timersHeld.push(this.timers.setTimeout(tick, this.evalEveryMs));
    return this;
  }

  #enter(i) {
    this.stage = i;
    this.rules.update(this.scope, { mode: 'canary', percent: this.stages[i] }, `rollout stage ${i + 1}`);
    this.#event('stage', { stage: i + 1 });
    if (i + 1 < this.stages.length) {
      this.timersHeld.push(this.timers.setTimeout(() => {
        if (this.state === 'rolling') this.#enter(i + 1);
      }, this.stageMs));
    } else {
      this.timersHeld.push(this.timers.setTimeout(() => {
        if (this.state === 'rolling') {
          this.state = 'done';
          this.#event('done');
        }
      }, this.stageMs));
    }
  }

  /** One check of the burn rate (called every evalEveryMs). */
  evaluate() {
    const long = this.monitor.window(this.monitor.longMs);
    const short = this.monitor.window(this.monitor.shortMs);
    this.peakBurn = Math.max(this.peakBurn, long.total >= this.minRequests ? short.burnRate : 0);
    const firing = long.total >= this.minRequests && long.burnRate > this.burnRateThreshold && short.burnRate > this.burnRateThreshold;
    if (firing && this.autoRollback) this.rollback('burn_rate', { longBurn: Math.round(long.burnRate * 10) / 10, shortBurn: Math.round(short.burnRate * 10) / 10 });
    return { long, short, firing };
  }

  /** Back to legacy now and stop promoting. */
  rollback(reason, details = {}) {
    if (this.state === 'rolled_back') return;
    this.state = 'rolled_back';
    this.rules.rollback(this.scope, reason);
    this.metrics?.rollbacks.inc({ scope: this.scope, reason });
    this.#event('rollback', { reason, ...details });
  }

  stop() {
    for (const h of this.timersHeld) this.timers.clearTimeout(h);
    if (this.state === 'rolling') this.state = 'stopped';
  }
}
