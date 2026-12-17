/**
 * One request inside a BFF: its time budget, its per-request cache (so the
 * same product asked for twice while building one screen is fetched once),
 * the DataLoader batches waiting to be flushed, the sections that were
 * dropped (a partial response), and what it cost downstream.
 *
 * Sections:
 * - `critical(name, fn)`: the screen is useless without it; a failure
 *   becomes the response status (504 out of time, 503 refused, 502 other).
 * - `optional(name, ms, fn, fallback)`: nice to have (recommendations,
 *   ratings on a card); it gets its own deadline inside the budget, and on
 *   any failure the screen is served without it and says so in `partial`.
 * @module context
 *
 * @author Animesh Kumar Dubey
 */

import { toBffError } from './errors.js';
import { silentLogger } from './log.js';
import { Budget, withDeadline } from './resilience.js';

export class RequestContext {
  /**
   * @param {object} options
   * @param {object} options.timers
   * @param {number} options.budgetMs the whole screen's server-side budget
   * @param {string} [options.requestId]
   * @param {Map<string, number>} [options.minVersions] read-your-writes tokens: "service:key" -> version
   * @param {object} [options.log]
   */
  constructor({ timers, budgetMs, requestId = '-', minVersions = new Map(), log = silentLogger }) {
    this.timers = timers;
    this.budget = new Budget(timers, budgetMs);
    this.requestId = requestId;
    this.minVersions = minVersions;
    this.log = log;
    this.requestCache = new Map();
    this.pending = new Map();
    this.degraded = [];
    this.stats = { calls: 0, retries: 0, keys: { request_cache: 0, shared_cache: 0, coalesced: 0, fetched: 0 } };
  }

  /** @returns {number} ms left in the budget */
  remaining() {
    return this.budget.remaining();
  }

  /** @param {string} service @param {string} key @returns {number|undefined} */
  minVersion(service, key) {
    return this.minVersions.get(`${service}:${key}`);
  }

  /**
   * @template T
   * @param {string} name
   * @param {() => Promise<T>} fn
   * @returns {Promise<T>}
   */
  async critical(name, fn) {
    try {
      return await fn();
    } catch (err) {
      throw toBffError(name, err);
    }
  }

  /**
   * @template T
   * @param {string} name
   * @param {number} ms the section's own deadline (capped by the budget)
   * @param {() => Promise<T>} fn
   * @param {T} fallback what the screen shows without it
   * @returns {Promise<T>}
   */
  async optional(name, ms, fn, fallback) {
    try {
      return await withDeadline(Promise.resolve().then(fn), this.budget.deadlineFor(ms), this.timers, name);
    } catch (err) {
      if (!this.degraded.includes(name)) this.degraded.push(name);
      this.log.warn('section dropped', { section: name, reason: err?.code ?? 'error', error: err?.message });
      return fallback;
    }
  }
}
