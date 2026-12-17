/**
 * Example 4: CDN edge caches with an origin shield.
 *
 *   viewer -> edge PoP (one per region, close to viewers)
 *          -> origin shield (one mid-tier cache in front of the origin)
 *          -> origin (object storage holding every segment)
 *
 * Video segments are immutable (a new encode gets new URLs), so they can be
 * cached for as long as there is room; no invalidation is ever needed. Each
 * edge keeps the most recently requested segments in a byte-bounded LRU.
 *
 * Why the shield? Without it every edge that misses goes to the origin, so
 * a segment that is popular in 4 regions costs the origin 4 fetches. With a
 * shield, edges miss into the shield, and the origin sees at most one
 * fetch per segment while the shield keeps it. Origin egress and origin
 * load drop; the price is one more hop on an edge miss.
 *
 * Everything is synchronous, so two simultaneous misses for one segment
 * cannot happen here. A real edge must collapse them ("request
 * coalescing"), or a new popular video sends a burst of identical
 * requests to the shield and origin.
 * @module cdn
 *
 * @author Animesh Kumar Dubey
 */

import { VideoError } from './errors.js';

/** An LRU bounded by total bytes, not by entry count. */
export class ByteLru {
  /** @type {Map<string, {value: unknown, size: number}>} insertion order = recency order */
  #map = new Map();

  /** @param {number} capacityBytes */
  constructor(capacityBytes) {
    if (!Number.isInteger(capacityBytes) || capacityBytes < 0) throw new RangeError('capacityBytes must be a non-negative integer');
    this.capacityBytes = capacityBytes;
    this.bytes = 0;
    this.hits = 0;
    this.misses = 0;
    this.evictions = 0;
  }

  /**
   * @param {string} key
   * @returns {unknown} the value (and marks it most recently used), or undefined
   */
  get(key) {
    const e = this.#map.get(key);
    if (!e) {
      this.misses++;
      return undefined;
    }
    this.hits++;
    this.#map.delete(key);
    this.#map.set(key, e);
    return e.value;
  }

  /**
   * Stores a value, evicting least recently used entries until it fits.
   * A value larger than the whole cache is not stored: evicting everything
   * and then still not fitting would just empty the cache.
   * @param {string} key
   * @param {unknown} value
   * @param {number} size bytes it occupies
   * @returns {boolean} whether it was stored
   */
  set(key, value, size) {
    if (size > this.capacityBytes) return false;
    const old = this.#map.get(key);
    if (old) {
      this.bytes -= old.size;
      this.#map.delete(key);
    }
    while (this.bytes + size > this.capacityBytes) {
      const [lruKey, lru] = this.#map.entries().next().value;
      this.#map.delete(lruKey);
      this.bytes -= lru.size;
      this.evictions++;
    }
    this.#map.set(key, { value, size });
    this.bytes += size;
    return true;
  }

  /** @returns {number} entries held */
  get size() {
    return this.#map.size;
  }

  /** @returns {string[]} keys, least recently used first */
  keys() {
    return [...this.#map.keys()];
  }

  /** @returns {{hits: number, misses: number, evictions: number, bytes: number, entries: number, hitRatio: number}} */
  stats() {
    const total = this.hits + this.misses;
    return { hits: this.hits, misses: this.misses, evictions: this.evictions, bytes: this.bytes, entries: this.#map.size, hitRatio: total === 0 ? 0 : this.hits / total };
  }
}

/** The origin: the authoritative store; counts what it serves. */
export class Origin {
  /** @param {(key: string) => Buffer|{length: number}|null} fetch reads an object, null if absent */
  constructor(fetch) {
    this.fetch = fetch;
    this.requests = 0;
    this.bytesServed = 0;
  }

  /**
   * @param {string} key
   * @returns {Buffer|{length: number}|null}
   */
  get(key) {
    this.requests++;
    const body = this.fetch(key);
    if (body) this.bytesServed += body.length;
    return body;
  }
}

/** Edge PoPs, an optional shield, and the origin behind them. */
export class CdnNetwork {
  /**
   * @param {object} options
   * @param {Origin} options.origin
   * @param {string[]} options.pops edge locations
   * @param {number} options.edgeCapacityBytes per edge
   * @param {number} [options.shieldCapacityBytes=0] 0 = no shield, edges go straight to the origin
   */
  constructor({ origin, pops, edgeCapacityBytes, shieldCapacityBytes = 0 }) {
    if (!Array.isArray(pops) || pops.length === 0) throw new RangeError('at least one PoP is needed');
    this.origin = origin;
    this.edges = new Map(pops.map((p) => [p, new ByteLru(edgeCapacityBytes)]));
    this.shield = shieldCapacityBytes > 0 ? new ByteLru(shieldCapacityBytes) : null;
  }

  /**
   * Serves one object through the tiers.
   * @param {string} key
   * @param {string} pop which edge the viewer reached (DNS / anycast picks it in production)
   * @returns {{body: Buffer|{length: number}, servedBy: 'edge'|'shield'|'origin'}|null} null if the origin has no such object
   * @throws {VideoError} 400 for an unknown PoP
   */
  get(key, pop) {
    const edge = this.edges.get(pop);
    if (!edge) throw new VideoError(400, `unknown edge PoP "${pop}"`);
    const cached = edge.get(key);
    if (cached !== undefined) return { body: cached, servedBy: 'edge' };
    let body;
    let servedBy = 'origin';
    if (this.shield) {
      body = this.shield.get(key);
      if (body !== undefined) servedBy = 'shield';
    }
    if (body === undefined) {
      body = this.origin.get(key);
      // A 404 is not cached: the segment may be published a moment later.
      if (!body) return null;
      this.shield?.set(key, body, body.length);
    }
    edge.set(key, body, body.length);
    return { body, servedBy };
  }

  /**
   * @returns {{edges: object, shield: object|null, origin: {requests: number, bytesServed: number}, edgeHitRatio: number}}
   */
  stats() {
    const edges = Object.fromEntries([...this.edges].map(([pop, lru]) => [pop, lru.stats()]));
    let hits = 0;
    let total = 0;
    for (const s of Object.values(edges)) {
      hits += s.hits;
      total += s.hits + s.misses;
    }
    return {
      edges, shield: this.shield ? this.shield.stats() : null,
      origin: { requests: this.origin.requests, bytesServed: this.origin.bytesServed },
      edgeHitRatio: total === 0 ? 0 : hits / total,
    };
  }
}
