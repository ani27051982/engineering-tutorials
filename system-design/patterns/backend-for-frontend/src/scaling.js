/**
 * Scaling a BFF tier.
 *
 * - `InstancePool`: BFF instances are STATELESS (their caches are only an
 *   optimisation), so a load balancer may send any request anywhere. It
 *   picks the instance with the fewest requests in flight (least
 *   outstanding, which routes around a slow instance), drops an instance
 *   that fails its health check, and retries an idempotent screen once on
 *   another instance if the first one dies under it. Scaling out is just
 *   adding instances: nothing to move.
 * - `HashRing`: the SHARED cache tier (a Redis cluster in production) is
 *   partitioned by key on a consistent-hash ring, so adding a shard moves
 *   about 1/N of the keys instead of nearly all of them.
 * - `HotKeyDetector`: one product on the home page of a campaign can take
 *   a large share of all reads, which all land on one cache shard. Keys
 *   above a share of the last window are "hot", and instances keep a copy
 *   in their own memory (a near cache) so the shard sees one read per
 *   instance per TTL instead of every read.
 * @module scaling
 *
 * @author Animesh Kumar Dubey
 */

/** FNV-1a, 32 bit: small, fast, deterministic across runs and languages. */
export function fnv1a32(text) {
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  // Final avalanche (murmur3 fmix32) so near-identical keys spread out.
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b) >>> 0;
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35) >>> 0;
  h ^= h >>> 16;
  return h >>> 0;
}

/** Consistent hashing with virtual nodes. */
export class HashRing {
  /** @param {string[]} nodes @param {{vnodes?: number}} [options] */
  constructor(nodes = [], { vnodes = 64 } = {}) {
    this.vnodes = vnodes;
    this.points = [];
    for (const n of nodes) this.add(n);
  }

  /** @param {string} node */
  add(node) {
    for (let v = 0; v < this.vnodes; v++) this.points.push({ h: fnv1a32(`${node}#${v}`), node });
    this.points.sort((a, b) => a.h - b.h || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  remove(node) {
    this.points = this.points.filter((p) => p.node !== node);
  }

  /** @param {string} key @returns {string} */
  nodeFor(key) {
    const h = fnv1a32(key);
    let lo = 0;
    let hi = this.points.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (this.points[mid].h < h) lo = mid + 1;
      else hi = mid;
    }
    return this.points[lo % this.points.length].node;
  }
}

/** Counts reads per key in fixed windows, one after the other, and flags the hot ones. */
export class HotKeyDetector {
  /**
   * @param {{now(): number}} timers
   * @param {{windowMs?: number, share?: number, minReads?: number}} [options]
   *   a key is hot when it had at least `share` of the reads (and `minReads`) in the last full window
   */
  constructor(timers, { windowMs = 1000, share = 0.02, minReads = 50 } = {}) {
    Object.assign(this, { timers, windowMs, share, minReads });
    this.windowStart = timers.now();
    this.counts = new Map();
    this.total = 0;
    this.hot = new Set();
  }

  #roll() {
    const now = this.timers.now();
    if (now - this.windowStart < this.windowMs) return;
    // After a gap of two windows or more, the last full window had no reads at all.
    const silent = now - this.windowStart >= 2 * this.windowMs;
    this.hot = new Set(silent ? [] : [...this.counts].filter(([, n]) => n >= this.minReads && n / this.total >= this.share).map(([k]) => k));
    this.counts = new Map();
    this.total = 0;
    this.windowStart = now - ((now - this.windowStart) % this.windowMs);
  }

  /** @param {string} key @returns {boolean} whether the key is hot now */
  record(key) {
    this.#roll();
    this.counts.set(key, (this.counts.get(key) ?? 0) + 1);
    this.total++;
    return this.hot.has(key);
  }

  /** @param {string} key */
  isHot(key) {
    this.#roll();
    return this.hot.has(key);
  }
}

/** Least-outstanding-requests balancing over stateless BFF instances. */
export class InstancePool {
  /** @param {Array<{id: string}>} instances */
  constructor(instances) {
    this.members = instances.map((instance) => ({ instance, outstanding: 0, up: true, served: 0, failed: 0 }));
    this.next = 0;
    this.retried = 0;
  }

  /** @returns {object|undefined} the member with the fewest requests in flight */
  pick(exclude = null) {
    let best;
    const n = this.members.length;
    for (let k = 0; k < n; k++) {
      const m = this.members[(this.next + k) % n];
      if (!m.up || m === exclude) continue;
      if (!best || m.outstanding < best.outstanding) best = m;
    }
    this.next = (this.next + 1) % Math.max(1, n);
    return best;
  }

  /** Adds an instance (scale out): it takes traffic at once, nothing to copy. */
  add(instance) {
    this.members.push({ instance, outstanding: 0, up: true, served: 0, failed: 0 });
  }

  /** The health check marks an instance down (or up again). */
  setUp(id, up) {
    const m = this.members.find((x) => x.instance.id === id);
    if (m) m.up = up;
  }

  /**
   * Runs an idempotent request on an instance; if that instance dies under
   * it (`err.instanceDown`), retries once on another.
   * @template T
   * @param {(instance: object) => Promise<T>} fn
   * @returns {Promise<T>}
   */
  async run(fn) {
    let tried = null;
    for (let attempt = 0; attempt < 2; attempt++) {
      const m = this.pick(tried);
      if (!m) throw new Error('no healthy instance');
      m.outstanding++;
      try {
        const r = await fn(m.instance);
        m.served++;
        return r;
      } catch (err) {
        m.failed++;
        if (!err?.instanceDown || attempt === 1) throw err;
        m.up = false; // the load balancer notices the reset connection
        tried = m;
        this.retried++;
      } finally {
        m.outstanding--;
      }
    }
    throw new Error('unreachable');
  }
}
