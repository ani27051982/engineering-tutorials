/**
 * Click analytics: total clicks per code, clicks per UTC day and top
 * referrers.
 *
 * In production clicks are not counted on the redirect's hot path: the
 * redirect emits an event to a log (Kafka, Kinesis) and a stream job
 * aggregates it, so a slow analytics database never slows redirects. This
 * in-memory version keeps the same shape: `record` is the event, the
 * summary is the aggregated read model.
 * @module analytics
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';

/** In-memory click aggregator. */
export class ClickAnalytics {
  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {number} [options.maxReferrers=5] how many a summary lists
   * @param {number} [options.maxHostsPerLink=1000] how many are counted by name; the rest count as "other"
   */
  constructor({ clock = systemClock, maxReferrers = 5, maxHostsPerLink = 1000 } = {}) {
    this.clock = clock;
    this.maxReferrers = maxReferrers;
    this.maxHostsPerLink = maxHostsPerLink;
    this.byCode = new Map();
  }

  /**
   * Records one click.
   * @param {string} code
   * @param {{referrer?: string|null, host?: string, atMs?: number}} [details]
   *   referrer: the raw Referer header; host: an already reduced referrer
   *   host (click events carry only that); atMs: the click's own time
   *   (event time) when it is processed later, default now
   */
  record(code, { referrer = null, host, atMs } = {}) {
    let s = this.byCode.get(code);
    if (!s) {
      s = { total: 0, byDay: new Map(), referrers: new Map(), firstClickMs: null, lastClickMs: null };
      this.byCode.set(code, s);
    }
    const now = atMs ?? this.clock.now();
    s.total++;
    // Events can arrive out of order, so keep the min and max, not first and last seen.
    s.firstClickMs = s.firstClickMs === null ? now : Math.min(s.firstClickMs, now);
    s.lastClickMs = s.lastClickMs === null ? now : Math.max(s.lastClickMs, now);
    // UTC day, so a click near midnight lands in the same bucket on every
    // server regardless of its time zone.
    const day = new Date(now).toISOString().slice(0, 10);
    s.byDay.set(day, (s.byDay.get(day) ?? 0) + 1);
    let source = host ?? referrerHost(referrer);
    // The client writes the Referer header, so made-up hosts must not be
    // able to grow this map without end.
    if (!s.referrers.has(source) && s.referrers.size >= this.maxHostsPerLink) source = 'other';
    s.referrers.set(source, (s.referrers.get(source) ?? 0) + 1);
  }

  /**
   * @param {string} code
   * @returns {{total: number, byDay: Object<string, number>, topReferrers: {referrer: string, clicks: number}[], firstClickMs: number|null, lastClickMs: number|null}}
   */
  summary(code) {
    const s = this.byCode.get(code);
    if (!s) return { total: 0, byDay: {}, topReferrers: [], firstClickMs: null, lastClickMs: null };
    const byDay = Object.fromEntries([...s.byDay.entries()].sort(([a], [b]) => (a < b ? -1 : 1)));
    // Sort by clicks, then name: a stable order makes output reproducible.
    const topReferrers = [...s.referrers.entries()]
      .sort(([ra, a], [rb, b]) => b - a || (ra < rb ? -1 : ra > rb ? 1 : 0))
      .slice(0, this.maxReferrers)
      .map(([referrer, clicks]) => ({ referrer, clicks }));
    return { total: s.total, byDay, topReferrers, firstClickMs: s.firstClickMs, lastClickMs: s.lastClickMs };
  }
}

/**
 * Reduces a Referer header to its host, so "https://news.ycombinator.com/item?id=1"
 * and "...?id=2" count as one source and full URLs (which can carry tokens
 * or personal data in the query string) are never stored.
 * @param {string|null|undefined} referrer
 * @returns {string} the host, or "direct" when absent or unparsable
 */
export function referrerHost(referrer) {
  if (!referrer) return 'direct';
  try {
    return new URL(referrer).host || 'direct';
  } catch {
    return 'direct';
  }
}
