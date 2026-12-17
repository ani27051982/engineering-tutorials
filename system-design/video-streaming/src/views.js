/**
 * View counting at scale: sharded counters, periodic aggregation, dedupe of
 * repeat views and watch time.
 *
 * A viral video can get hundreds of thousands of views a second. Writing
 * all of them to one row (one key on one node) makes that node the
 * bottleneck, so the counter is split:
 *
 *   view event --> dedupe (event id, then user + video within a window)
 *              --> sub-counter  "<video>#<k>", k = hash(event id) % fanout
 *              --> the counter node that owns that key on a hash ring
 *
 *   every aggregation interval:  displayed[video] += pending deltas of all
 *                                its sub-counters (then they reset to 0)
 *
 * The page shows `displayed`: it is **eventually consistent**, behind the
 * truth by at most one aggregation interval. `exactCount()` is the strong
 * alternative: it reads every sub-counter of the video at read time, which
 * costs `fanout` node reads per page view instead of zero.
 *
 * Increments are commutative deltas (`pending += 1` on the owning node),
 * never "read the count, add one, write it back", which would lose updates
 * when two servers interleave (see the unit test that shows the anomaly).
 *
 * Fanout adapts to load: a video counted more than `hot.threshold` times
 * within `hot.windowMs` gets `hot.fanout` sub-counters, so its writes spread
 * over several nodes, while the long tail keeps one sub-counter (one row,
 * one read to aggregate).
 * @module views
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { hash32 } from './errors.js';
import { HashRing } from './partition.js';

/** Default counter nodes. */
export const DEFAULT_COUNTER_NODES = Object.freeze(['cnt-0', 'cnt-1', 'cnt-2', 'cnt-3']);

/** A Map with a size bound: inserting past it drops the oldest entries. */
class BoundedMap {
  /** @param {number} capacity */
  constructor(capacity) {
    this.capacity = capacity;
    this.map = new Map();
    this.dropped = 0;
  }

  get(k) {
    return this.map.get(k);
  }

  set(k, v) {
    this.map.delete(k);
    this.map.set(k, v);
    while (this.map.size > this.capacity) {
      this.map.delete(this.map.keys().next().value);
      this.dropped++;
    }
  }

  get size() {
    return this.map.size;
  }
}

/** Sharded, deduplicated, periodically aggregated view counter. */
export class ViewCounter {
  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {string[]} [options.nodes] counter nodes
   * @param {number} [options.vnodes=64]
   * @param {number} [options.fanout=1] sub-counters per video by default
   * @param {{threshold: number, windowMs: number, fanout: number}|null} [options.hot]
   *   raise the fanout of a video counted more than `threshold` times in `windowMs`
   * @param {number} [options.dedupeWindowMs=1 h] a user's repeat views of one video inside it count once
   * @param {number} [options.minWatchMs=30 s] a play shorter than this (or half the video) is not a view
   * @param {number} [options.dedupeCapacity=1e6] entries kept for dedupe (memory bound)
   */
  constructor({
    clock = systemClock, nodes = DEFAULT_COUNTER_NODES, vnodes = 64, fanout = 1,
    hot = { threshold: 100, windowMs: 1000, fanout: 8 }, dedupeWindowMs = 3_600_000, minWatchMs = 30_000, dedupeCapacity = 1_000_000,
  } = {}) {
    Object.assign(this, { clock, fanout, hot, dedupeWindowMs, minWatchMs });
    this.ring = new HashRing({ nodes, vnodes });
    /** node -> Map(subKey -> {views, watchMs, since}) pending deltas */
    this.nodes = new Map(nodes.map((n) => [n, { pending: new Map(), writes: 0, reads: 0 }]));
    /** video -> displayed totals (the materialised row the page reads) */
    this.displayed = new Map();
    this.seenEvents = new BoundedMap(dedupeCapacity);
    this.lastCounted = new BoundedMap(dedupeCapacity);
    /** video -> {windowStart, count, fanout} */
    this.heat = new Map();
    this.stats = { received: 0, counted: 0, repeat: 0, duplicateEvent: 0, tooShort: 0, aggregations: 0, lagSamplesMs: [] };
  }

  /** @returns {number} sub-counters currently used for `videoId` */
  fanoutOf(videoId) {
    return this.heat.get(videoId)?.fanout ?? this.fanout;
  }

  #touchHeat(videoId, now) {
    let h = this.heat.get(videoId);
    if (!h) this.heat.set(videoId, (h = { windowStart: now, count: 0, fanout: this.fanout }));
    if (this.hot && now - h.windowStart >= this.hot.windowMs) {
      h.windowStart = now;
      h.count = 0;
    }
    h.count++;
    // Once hot, stay hot: shrinking the fanout would strand pending deltas
    // on sub-counters nobody aggregates; aggregation reads every key anyway.
    if (this.hot && h.count > this.hot.threshold && h.fanout < this.hot.fanout) h.fanout = this.hot.fanout;
  }

  /**
   * Records one play report from a player (sent at the end of a session or
   * on a heartbeat). Delivery is at-least-once, so the same event may come
   * twice; `eventId` makes it idempotent.
   * @param {{eventId: string, videoId: string, userId: string, watchMs: number, durationMs?: number}} event
   * @returns {{counted: boolean, reason: 'counted'|'repeat'|'duplicate_event'|'too_short'}}
   */
  record({ eventId, videoId, userId, watchMs, durationMs }) {
    if (typeof eventId !== 'string' || typeof videoId !== 'string' || typeof userId !== 'string') throw new TypeError('eventId, videoId and userId must be strings');
    if (!Number.isFinite(watchMs) || watchMs < 0) throw new RangeError('watchMs must be a non-negative number');
    const now = this.clock.now();
    this.stats.received++;
    if (this.seenEvents.get(eventId) !== undefined) {
      this.stats.duplicateEvent++;
      return { counted: false, reason: 'duplicate_event' };
    }
    this.seenEvents.set(eventId, now);
    // Watch time always counts (it is what ranking uses); a view needs a real play.
    const threshold = Number.isFinite(durationMs) && durationMs > 0 ? Math.min(this.minWatchMs, durationMs / 2) : this.minWatchMs;
    let reason = 'counted';
    if (watchMs < threshold) reason = 'too_short';
    else {
      const key = `${userId}|${videoId}`;
      const last = this.lastCounted.get(key);
      if (last !== undefined && now - last < this.dedupeWindowMs) reason = 'repeat';
      else this.lastCounted.set(key, now);
    }
    if (reason === 'counted') this.#touchHeat(videoId, now);
    const k = hash32(eventId) % this.fanoutOf(videoId);
    const subKey = `${videoId}#${k}`;
    const node = this.nodes.get(this.ring.owner(subKey));
    let p = node.pending.get(subKey);
    if (!p) node.pending.set(subKey, (p = { views: 0, watchMs: 0, since: now }));
    if (p.views === 0 && p.watchMs === 0) p.since = now;
    // A delta, applied by the node that owns the key: never read-modify-write.
    if (reason === 'counted') p.views++;
    p.watchMs += watchMs;
    node.writes++;
    if (reason === 'counted') this.stats.counted++;
    else if (reason === 'repeat') this.stats.repeat++;
    else this.stats.tooShort++;
    return { counted: reason === 'counted', reason };
  }

  /**
   * Folds every pending delta into the displayed totals (the periodic job).
   * @returns {{subCounters: number, views: number, maxLagMs: number}}
   */
  aggregate() {
    const now = this.clock.now();
    let subCounters = 0;
    let views = 0;
    let maxLagMs = 0;
    for (const node of this.nodes.values()) {
      for (const [subKey, p] of node.pending) {
        if (p.views === 0 && p.watchMs === 0) continue;
        node.reads++;
        const videoId = subKey.slice(0, subKey.lastIndexOf('#'));
        const d = this.displayed.get(videoId) ?? { views: 0, watchMs: 0, updatedAt: 0 };
        d.views += p.views;
        d.watchMs += p.watchMs;
        d.updatedAt = now;
        this.displayed.set(videoId, d);
        views += p.views;
        subCounters++;
        maxLagMs = Math.max(maxLagMs, now - p.since);
        this.stats.lagSamplesMs.push(now - p.since);
        p.views = 0;
        p.watchMs = 0;
      }
    }
    this.stats.aggregations++;
    if (this.stats.lagSamplesMs.length > 100_000) this.stats.lagSamplesMs.splice(0, 50_000);
    return { subCounters, views, maxLagMs };
  }

  /**
   * The eventually consistent count shown on the watch page (no node reads).
   * @param {string} videoId
   * @returns {{views: number, watchMs: number, updatedAt: number}}
   */
  count(videoId) {
    const d = this.displayed.get(videoId);
    return d ? { ...d } : { views: 0, watchMs: 0, updatedAt: 0 };
  }

  /**
   * The strongly consistent count: displayed plus every pending delta.
   * Costs one read per sub-counter of the video.
   * @param {string} videoId
   * @returns {{views: number, watchMs: number, nodeReads: number}}
   */
  exactCount(videoId) {
    const d = this.count(videoId);
    let nodeReads = 0;
    // Every key below the current fanout may hold deltas (the fanout only grows).
    for (let k = 0; k < this.fanoutOf(videoId); k++) {
      const subKey = `${videoId}#${k}`;
      const node = this.nodes.get(this.ring.owner(subKey));
      node.reads++;
      nodeReads++;
      const p = node.pending.get(subKey);
      if (p) {
        d.views += p.views;
        d.watchMs += p.watchMs;
      }
    }
    return { views: d.views, watchMs: d.watchMs, nodeReads };
  }

  /** @returns {number} views received but not yet aggregated */
  pendingViews() {
    let n = 0;
    for (const node of this.nodes.values()) for (const p of node.pending.values()) n += p.views;
    return n;
  }

  /** @returns {number} age in ms of the oldest pending delta (0 when nothing is pending) */
  oldestPendingMs() {
    const now = this.clock.now();
    let oldest = 0;
    for (const node of this.nodes.values()) {
      for (const p of node.pending.values()) if (p.views > 0 || p.watchMs > 0) oldest = Math.max(oldest, now - p.since);
    }
    return oldest;
  }

  /**
   * Adds a counter node and moves the sub-counters it now owns (with their
   * pending deltas) to it. Nothing is lost or double counted.
   * @param {string} name
   * @returns {{moved: number, total: number}}
   */
  addNode(name) {
    if (this.nodes.has(name)) return { moved: 0, total: 0 };
    this.ring.addNode(name);
    const target = { pending: new Map(), writes: 0, reads: 0 };
    this.nodes.set(name, target);
    let moved = 0;
    let total = 0;
    for (const [nodeName, node] of this.nodes) {
      if (nodeName === name) continue;
      for (const [subKey, p] of [...node.pending]) {
        total++;
        if (this.ring.owner(subKey) === name) {
          node.pending.delete(subKey);
          target.pending.set(subKey, p);
          moved++;
        }
      }
    }
    return { moved, total };
  }

  /** @returns {Record<string, {writes: number, reads: number, subCounters: number}>} */
  nodeStats() {
    return Object.fromEntries([...this.nodes].map(([n, s]) => [n, { writes: s.writes, reads: s.reads, subCounters: s.pending.size }]));
  }
}
