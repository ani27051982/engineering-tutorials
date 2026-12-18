/**
 * Partitioning: which shard owns a key.
 *
 *   inboxes          by USER id (all devices of a user on one shard, so a
 *                    send to that user is one write batch on one shard)
 *   sequencers       by CONVERSATION id (one owner hands out the seq numbers)
 *   connection       by DEVICE id (a lookup table, not a hash: a device is
 *   registry         wherever the load balancer put its connection)
 *
 * A consistent hash ring with virtual nodes moves about 1/(N+1) of the keys
 * when a shard is added; `hash % N` moves about N/(N+1) of them, which for
 * inboxes means copying almost every undelivered message. `movedFraction`
 * measures both on the same keys.
 * @module partitioning
 *
 * Author: Animesh Kumar Dubey
 */

/** FNV-1a 32 bit, then a murmur-style finaliser so close strings spread. */
export function hash32(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/** A consistent hash ring with virtual nodes. */
export class HashRing {
  /**
   * @param {string[]} shards
   * @param {number} [vnodes] points per shard
   */
  constructor(shards, vnodes = 128) {
    this.vnodes = vnodes;
    this.shards = [...shards];
    this.build();
  }

  build() {
    const points = [];
    for (const s of this.shards) for (let v = 0; v < this.vnodes; v++) points.push([hash32(`${s}#${v}`), s]);
    points.sort((a, b) => a[0] - b[0] || (a[1] < b[1] ? -1 : 1));
    this.hashes = Uint32Array.from(points.map((p) => p[0]));
    this.owners = points.map((p) => p[1]);
  }

  /** @param {string} key @returns {string} owning shard */
  owner(key) {
    const h = hash32(key);
    let lo = 0;
    let hi = this.hashes.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (this.hashes[mid] < h) lo = mid + 1;
      else hi = mid;
    }
    return this.owners[lo === this.hashes.length ? 0 : lo];
  }

  /** A new ring with one more shard. */
  with(shard) {
    return new HashRing([...this.shards, shard], this.vnodes);
  }
}

/** `hash % N`, for comparison. */
export class ModuloPartitioner {
  constructor(shards) {
    this.shards = [...shards];
  }

  owner(key) {
    return this.shards[hash32(key) % this.shards.length];
  }

  with(shard) {
    return new ModuloPartitioner([...this.shards, shard]);
  }
}

/**
 * Share of keys whose owner changes from `a` to `b`.
 * @param {{owner(k: string): string}} a
 * @param {{owner(k: string): string}} b
 * @param {string[]} keys
 */
export function movedFraction(a, b, keys) {
  let moved = 0;
  for (const k of keys) if (a.owner(k) !== b.owner(k)) moved++;
  return keys.length ? moved / keys.length : 0;
}

/** Load per shard for weighted keys: max / mean (1 is perfectly even). */
export function skew(partitioner, weighted) {
  const load = new Map(partitioner.shards.map((s) => [s, 0]));
  for (const [k, w] of weighted) load.set(partitioner.owner(k), load.get(partitioner.owner(k)) + w);
  const values = [...load.values()];
  const mean = values.reduce((a, b) => a + b, 0) / values.length;
  return { maxOverMean: mean ? Math.max(...values) / mean : 0, load: Object.fromEntries(load) };
}
