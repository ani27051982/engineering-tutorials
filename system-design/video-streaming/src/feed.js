/**
 * A simple home feed and "up next" list: candidate generation from two
 * sources, a time budget, and a fallback.
 *
 *   subscriptions  recent uploads of the channels the user follows
 *   popular        the most viewed videos in a category (from the
 *                  eventually consistent view counts)
 *
 * Real recommenders run many candidate generators and a learned ranker;
 * the part that matters for the system design is the same: each source is
 * a call to another service that can be slow, the page has a latency
 * budget, and the feed must never be empty. So:
 *
 *   - sources run in parallel; a source that has not answered within
 *     `budgetMs` is dropped for this request (the response says which, and
 *     is marked `degraded`);
 *   - whatever is missing is filled from a **fallback** list (global
 *     popular videos, precomputed and cached on every server), so even
 *     with every source down the user gets a full page;
 *   - candidates are merged (2 subscription items, then 1 popular),
 *     deduplicated, and filtered (not ready, blocked, just watched).
 *
 * Source latency is injected (`latency(source, userId)`), so tests and the
 * simulation decide which source is slow without sleeping.
 * @module feed
 *
 * @author Animesh Kumar Dubey
 */

import { VideoError } from './errors.js';

/** Video metadata the feed needs: channel, category and publish time. */
export class Catalog {
  /** @type {Map<string, {videoId: string, title: string, channel: string, category: string, publishedAt: number}>} */
  #videos = new Map();
  /** @type {Map<string, string[]>} channel -> video ids, newest last */
  #byChannel = new Map();

  /**
   * @param {{videoId: string, title: string, channel: string, category: string, publishedAt: number}} v
   */
  add(v) {
    if (this.#videos.has(v.videoId)) return;
    this.#videos.set(v.videoId, { ...v });
    const list = this.#byChannel.get(v.channel) ?? [];
    list.push(v.videoId);
    this.#byChannel.set(v.channel, list);
  }

  /** @param {string} id */
  get(id) {
    return this.#videos.get(id);
  }

  /** @returns {object[]} every video */
  all() {
    return [...this.#videos.values()];
  }

  /**
   * @param {string} channel
   * @param {number} limit
   * @returns {string[]} newest first
   */
  recent(channel, limit) {
    return (this.#byChannel.get(channel) ?? []).slice(-limit).reverse();
  }
}

/** Builds the home feed and the up-next list. */
export class FeedService {
  /**
   * @param {object} options
   * @param {Catalog} options.catalog
   * @param {(videoId: string) => number} options.views displayed view count
   * @param {(videoId: string) => boolean} options.visible ready and not blocked
   * @param {{now(): number}} options.clock
   * @param {number} [options.budgetMs=80]
   * @param {number} [options.size=10]
   * @param {(source: string, userId: string) => number} [options.latency] simulated latency of each source call
   */
  constructor({ catalog, views, visible, clock, budgetMs = 80, size = 10, latency = () => 0 }) {
    Object.assign(this, { catalog, views, visible, clock, budgetMs, size, latency });
    /** user -> Set of channels */
    this.subscriptions = new Map();
    /** user -> recently watched ids (newest last) */
    this.history = new Map();
    this.stats = { requests: 0, degraded: 0, fallbackItems: 0, timeouts: { subscriptions: 0, channel: 0, popular: 0 } };
  }

  /** @param {string} userId @param {string} channel */
  subscribe(userId, channel) {
    if (typeof userId !== 'string' || userId === '' || typeof channel !== 'string' || channel === '') throw new VideoError(400, 'user and channel are required');
    const s = this.subscriptions.get(userId) ?? new Set();
    s.add(channel);
    this.subscriptions.set(userId, s);
  }

  /** Remembers a watched video (kept short: the last 50). */
  watched(userId, videoId) {
    const h = this.history.get(userId) ?? [];
    h.push(videoId);
    if (h.length > 50) h.shift();
    this.history.set(userId, h);
  }

  /**
   * Most viewed visible videos, optionally in one category. Computed on
   * the fly here; in production a periodic job writes a top-K table per
   * category and the feed reads it.
   */
  popular(category = null, limit = 50) {
    return this.catalog.all()
      .filter((v) => (category === null || v.category === category) && this.visible(v.videoId))
      .map((v) => ({ id: v.videoId, views: this.views(v.videoId) }))
      .sort((a, b) => b.views - a.views || (a.id < b.id ? -1 : 1))
      .slice(0, limit)
      .map((x) => x.id);
  }

  #fromSubscriptions(userId) {
    const out = [];
    for (const ch of this.subscriptions.get(userId) ?? []) out.push(...this.catalog.recent(ch, 10));
    return out
      .map((id) => this.catalog.get(id))
      .sort((a, b) => b.publishedAt - a.publishedAt || (a.videoId < b.videoId ? -1 : 1))
      .map((v) => v.videoId);
  }

  /**
   * Runs the sources against the budget and merges what came back.
   * @param {string} userId
   * @param {{name: string, reason: string, run: () => string[]}[]} sources primary first, then popular
   * @param {Set<string>} exclude
   */
  #assemble(userId, sources, exclude) {
    this.stats.requests++;
    const report = {};
    const lists = [];
    let elapsed = 0;
    for (const s of sources) {
      const ms = this.latency(s.name, userId);
      if (ms > this.budgetMs) {
        // Timed out: we stop waiting at the budget and go on without it.
        report[s.name] = { ok: false, ms: this.budgetMs };
        this.stats.timeouts[s.name] = (this.stats.timeouts[s.name] ?? 0) + 1;
        elapsed = this.budgetMs;
        continue;
      }
      report[s.name] = { ok: true, ms };
      elapsed = Math.max(elapsed, ms); // parallel calls: the slowest one sets the time
      lists.push({ name: s.name, ids: s.run() });
    }
    const items = [];
    const seen = new Set(exclude);
    const take = (id, reason) => {
      if (items.length >= this.size || seen.has(id) || !this.visible(id)) return;
      seen.add(id);
      items.push({ videoId: id, reason });
    };
    // Interleave: two items of the primary source, then one popular, and so on.
    const [primary, secondary] = sources;
    const subs = lists.find((l) => l.name === primary.name)?.ids ?? [];
    const pop = lists.find((l) => l.name === secondary.name)?.ids ?? [];
    for (let i = 0, j = 0; (i < subs.length || j < pop.length) && items.length < this.size;) {
      if (i < subs.length) take(subs[i++], primary.reason);
      if (i < subs.length) take(subs[i++], primary.reason);
      if (j < pop.length) take(pop[j++], secondary.reason);
    }
    let fallback = 0;
    if (items.length < this.size) {
      for (const id of this.popular(null, this.size * 3)) {
        const before = items.length;
        take(id, 'fallback');
        fallback += items.length - before;
      }
    }
    const degraded = Object.values(report).some((r) => !r.ok);
    if (degraded) this.stats.degraded++;
    this.stats.fallbackItems += fallback;
    return { items, degraded, fallbackItems: fallback, sources: report, elapsedMs: elapsed };
  }

  /**
   * The home feed of a user.
   * @param {string} userId
   * @param {{category?: string}} [options] category for the popular source
   */
  home(userId, { category = null } = {}) {
    if (typeof userId !== 'string' || userId === '') throw new VideoError(400, 'user is required');
    const watched = new Set((this.history.get(userId) ?? []).slice(-20));
    return this.#assemble(userId, [
      { name: 'subscriptions', reason: 'subscription', run: () => this.#fromSubscriptions(userId) },
      { name: 'popular', reason: 'popular', run: () => this.popular(category, 30) },
    ], watched);
  }

  /**
   * Up next for someone watching `videoId`: the same channel's newest
   * uploads, then popular in the same category.
   * @param {string} videoId
   * @param {string} userId
   * @throws {VideoError} 404
   */
  upNext(videoId, userId) {
    const v = this.catalog.get(videoId);
    if (!v) throw new VideoError(404, 'video not found');
    const watched = new Set([videoId, ...(this.history.get(userId) ?? []).slice(-20)]);
    return this.#assemble(userId, [
      { name: 'channel', reason: 'same_channel', run: () => this.catalog.recent(v.channel, 10) },
      { name: 'popular', reason: 'popular_in_category', run: () => this.popular(v.category, 30) },
    ], watched);
  }
}
