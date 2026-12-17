/**
 * A multi-tier CDN on a clock: edge PoPs, regional caches, one origin
 * shield, the origin; popularity-based placement and request collapsing.
 *
 *   viewer -> edge PoP (many, small, close)        ~10 ms away
 *          -> regional cache (one per region, big) +20 ms
 *          -> origin shield (one, in front of origin) +30 ms
 *          -> origin (object storage)               +100 ms
 *
 * cdn.js answers "which tier served it". This module also models **when**
 * an object arrives, because two effects only exist in time:
 *
 * Cache-fill storm. A video goes viral: thousands of viewers ask for its
 * first segment within the 150 ms it takes to fetch it once. Every one of
 * them misses (the object is not there yet), and without coordination
 * every miss goes upstream: the origin serves the same segment hundreds of
 * times at the worst moment. **Request collapsing** fixes it at a tier: a
 * miss for an object already being fetched waits for that fetch instead
 * of starting another (`collapse: 'shield'` does it at the shield, `'all'`
 * at every tier).
 *
 * Popularity-based placement. Edges are small; a long-tail video watched
 * once in a PoP evicts segments that many viewers want. With
 * `edgeAdmitAfter: 2`, an edge stores an object only on its second request
 * within `popularityWindowMs`; the first request is served through the
 * edge from the regional tier, which stores everything. Popular segments
 * end up at the edge, the long tail lives in the regional tier.
 *
 * The origin has a limit on concurrent fetches; beyond it a fetch is
 * refused (503) and the player retries: an overloaded origin sheds load
 * instead of slowing every request down.
 * @module tiered-cdn
 *
 * @author Animesh Kumar Dubey
 */

import { ByteLru } from './cdn.js';
import { VideoError } from './errors.js';

/** Round-trip time from the viewer to each tier and between tiers, ms. */
export const DEFAULT_HOPS = Object.freeze({ viewerToEdge: 10, edgeToRegional: 20, regionalToShield: 30, toOrigin: 100 });

/** One cache tier: a byte LRU of {size, readyAt}, plus counters. */
class Tier {
  constructor(name, capacityBytes, { collapse, admitAfter = 1, windowMs = 60_000 }) {
    this.name = name;
    this.lru = new ByteLru(capacityBytes);
    Object.assign(this, { collapse, admitAfter, windowMs });
    this.seen = new Map(); // key -> requests in the current window (the "doorkeeper")
    this.windowStart = 0;
    this.stats = { requests: 0, hits: 0, collapsed: 0, misses: 0, notAdmitted: 0, bytesOut: 0 };
  }

  /** Counts a request for the admission decision; true when the object may be stored. */
  admit(key, now) {
    if (this.admitAfter <= 1) return true;
    if (now - this.windowStart >= this.windowMs || this.seen.size > 1_000_000) {
      this.seen.clear();
      this.windowStart = now;
    }
    const n = (this.seen.get(key) ?? 0) + 1;
    this.seen.set(key, n);
    return n >= this.admitAfter;
  }
}

/** Edges grouped by region, regional caches, an optional shield, the origin. */
export class TieredCdn {
  /**
   * @param {object} options
   * @param {(key: string) => number|null} options.origin size in bytes of an object, null if absent
   * @param {Record<string, string[]>} options.regions region -> its edge PoPs
   * @param {number} options.edgeBytes per edge
   * @param {number} [options.regionalBytes=0] per region; 0 = no regional tier
   * @param {number} [options.shieldBytes=0] 0 = no shield
   * @param {'none'|'shield'|'all'} [options.collapse='none']
   * @param {number} [options.edgeAdmitAfter=1] requests at an edge before it stores an object
   * @param {number} [options.popularityWindowMs=60000]
   * @param {number} [options.originConcurrency=Infinity] concurrent origin fetches before 503
   * @param {object} [options.hops] see DEFAULT_HOPS
   */
  constructor({
    origin, regions, edgeBytes, regionalBytes = 0, shieldBytes = 0, collapse = 'none', edgeAdmitAfter = 1, popularityWindowMs = 60_000,
    originConcurrency = Infinity, hops = DEFAULT_HOPS,
  }) {
    if (!['none', 'shield', 'all'].includes(collapse)) throw new RangeError('collapse must be none, shield or all');
    this.originFetch = origin;
    this.hops = { ...DEFAULT_HOPS, ...hops };
    this.originConcurrency = originConcurrency;
    const all = collapse === 'all';
    this.edges = new Map();
    this.regionOf = new Map();
    this.regionals = new Map();
    for (const [region, pops] of Object.entries(regions)) {
      if (regionalBytes > 0) this.regionals.set(region, new Tier(`regional:${region}`, regionalBytes, { collapse: all }));
      for (const pop of pops) {
        this.edges.set(pop, new Tier(`edge:${pop}`, edgeBytes, { collapse: all, admitAfter: edgeAdmitAfter, windowMs: popularityWindowMs }));
        this.regionOf.set(pop, region);
      }
    }
    if (this.edges.size === 0) throw new RangeError('at least one edge PoP is needed');
    this.shield = shieldBytes > 0 ? new Tier('shield', shieldBytes, { collapse: collapse !== 'none' }) : null;
    this.origin = { requests: 0, bytes: 0, refused: 0, inflight: [] };
    /** per-key origin fetch counts, for "how often did the origin serve the viral video" */
    this.originByKey = new Map();
  }

  /** Zeroes every counter (after a warm-up), keeping what is cached. */
  resetStats() {
    for (const t of [...this.edges.values(), ...this.regionals.values(), ...(this.shield ? [this.shield] : [])]) {
      for (const k of Object.keys(t.stats)) t.stats[k] = 0;
    }
    Object.assign(this.origin, { requests: 0, bytes: 0, refused: 0 });
    this.originByKey.clear();
  }

  /** @returns {string[]} edge PoP names */
  pops() {
    return [...this.edges.keys()];
  }

  /**
   * Fetches one object at virtual time `now`.
   * @param {string} key
   * @param {string} pop the viewer's edge
   * @param {number} now ms
   * @returns {{ok: true, servedBy: string, firstByteMs: number, bytes: number} | {ok: false, status: 503|404}}
   * @throws {VideoError} 400 unknown PoP
   */
  get(key, pop, now) {
    const edge = this.edges.get(pop);
    if (!edge) throw new VideoError(400, `unknown edge PoP "${pop}"`);
    const path = [[edge, this.hops.edgeToRegional]];
    const regional = this.regionals.get(this.regionOf.get(pop));
    if (regional) path.push([regional, this.hops.regionalToShield]);
    if (this.shield) path.push([this.shield, 0]);
    const r = this.#fetch(path, 0, key, now);
    if (!r.ok) return r;
    return { ok: true, servedBy: r.servedBy, firstByteMs: r.readyAt - now + this.hops.viewerToEdge, bytes: r.size };
  }

  #fetch(path, i, key, now) {
    if (i === path.length) return this.#fromOrigin(key, now);
    const [tier, hopUp] = path[i];
    tier.stats.requests++;
    const admit = tier.admit(key, now);
    // Peek without disturbing recency for a not-yet-arrived object.
    const entry = tier.lru.get(key);
    if (entry !== undefined) {
      if (entry.readyAt <= now) {
        tier.stats.hits++;
        tier.stats.bytesOut += entry.size;
        return { ok: true, readyAt: now, size: entry.size, servedBy: tier.name.split(':')[0] };
      }
      if (tier.collapse) {
        // Someone is already fetching it: wait for that fetch.
        tier.stats.collapsed++;
        tier.stats.bytesOut += entry.size;
        return { ok: true, readyAt: entry.readyAt, size: entry.size, servedBy: tier.name.split(':')[0] };
      }
    }
    tier.stats.misses++;
    const up = this.#fetch(path, i + 1, key, now);
    if (!up.ok) return up;
    // The object reaches this tier one hop after it left the next one.
    const readyAt = up.readyAt + (i + 1 < path.length ? hopUp : 0);
    if (admit) {
      // Keep the earliest arrival if a parallel (uncollapsed) fetch is already on its way.
      const keep = entry !== undefined ? Math.min(entry.readyAt, readyAt) : readyAt;
      tier.lru.set(key, { size: up.size, readyAt: keep }, up.size);
    } else tier.stats.notAdmitted++;
    tier.stats.bytesOut += up.size;
    return { ok: true, readyAt, size: up.size, servedBy: up.servedBy };
  }

  #fromOrigin(key, now) {
    const o = this.origin;
    o.inflight = o.inflight.filter((end) => end > now);
    if (o.inflight.length >= this.originConcurrency) {
      o.refused++;
      return { ok: false, status: 503 };
    }
    const size = this.originFetch(key);
    if (size === null || size === undefined) return { ok: false, status: 404 };
    const readyAt = now + this.hops.toOrigin;
    o.inflight.push(readyAt);
    o.requests++;
    o.bytes += size;
    this.originByKey.set(key, (this.originByKey.get(key) ?? 0) + 1);
    return { ok: true, readyAt, size, servedBy: 'origin' };
  }

  /**
   * Hit ratio per tier: (hits + collapsed) / requests that reached it.
   * @returns {{edge: object, regional: object|null, shield: object|null, origin: object}}
   */
  stats() {
    const sum = (tiers) => {
      const s = { requests: 0, hits: 0, collapsed: 0, misses: 0, notAdmitted: 0, bytesOut: 0 };
      for (const t of tiers) for (const k of Object.keys(s)) s[k] += t.stats[k];
      return { ...s, hitRatio: s.requests === 0 ? 0 : (s.hits + s.collapsed) / s.requests };
    };
    return {
      edge: sum(this.edges.values()),
      regional: this.regionals.size > 0 ? sum(this.regionals.values()) : null,
      shield: this.shield ? sum([this.shield]) : null,
      origin: { requests: this.origin.requests, bytes: this.origin.bytes, refused: this.origin.refused },
    };
  }
}
