/**
 * Three ways to make short codes, side by side:
 *
 * 1. Key generation service (KGS) with ID ranges: a central allocator hands
 *    each app server a block of integers ("10,000 ids starting at
 *    4,520,000"); the server then issues ids from its block with no network
 *    call. One coordination call per 10,000 links.
 * 2. Snowflake (snowflake.js): no coordination at all, but longer codes.
 * 3. Hash and retry: hash the URL, keep 7 characters, and on a collision
 *    try again with a different salt.
 *
 * Range ids are sequential, so the codes would be trivially enumerable
 * ("aaaaab", "aaaaac", ...). FeistelCodec permutes them with a keyed,
 * format-preserving cipher over [0, 62^7): every id still maps to exactly
 * one 7-character code and back, but neighbours look unrelated.
 * @module keygen
 *
 * @author Animesh Kumar Dubey
 */

import { createHash, createHmac } from 'node:crypto';
import * as base62 from './base62.js';
import { StoreUnavailableError } from './store.js';

/**
 * The durable "next free id" (a database row updated with
 * `UPDATE ... SET next = next + :size RETURNING next`, or a ZooKeeper / etcd
 * counter). addAndGet is atomic, so several allocator processes can share it.
 */
export class DurableCounter {
  /** @param {number} [start=0] */
  constructor(start = 0) {
    this.value = start;
    this.writes = 0;
  }

  /** @param {number} n @returns {number} the value after adding */
  addAndGet(n) {
    this.writes++;
    this.value += n;
    return this.value;
  }
}

/** The key generation service: hands out ranges, never the same one twice. */
export class RangeAllocator {
  /**
   * @param {object} [options]
   * @param {number} [options.rangeSize=10000]
   * @param {DurableCounter} [options.durable] shared with every allocator replica
   */
  constructor({ rangeSize = 10_000, durable = new DurableCounter() } = {}) {
    this.rangeSize = rangeSize;
    this.durable = durable;
    this.failAfterPersist = 0; // test hook: crash between persisting and replying
    this.issued = [];
  }

  /**
   * Reserves the next range. The high-water mark is persisted BEFORE the
   * range is handed out (write-ahead), so an allocator crash at any point
   * can skip a range but never hand one out twice.
   * @param {string} serverId who asks (for the audit trail)
   * @returns {{start: number, end: number}} half-open [start, end)
   */
  allocate(serverId) {
    const end = this.durable.addAndGet(this.rangeSize);
    const start = end - this.rangeSize;
    if (this.failAfterPersist > 0) {
      this.failAfterPersist--;
      throw new Error('allocator crashed after persisting the range');
    }
    this.issued.push({ serverId, start, end });
    return { start, end };
  }
}

/**
 * The id source inside one app server. Issues ids from its current range
 * and fetches the next range when 10% of the current one is left, so a
 * request does not have to wait for the allocator (production does that
 * fetch in the background). If the allocator is down at that moment, the ids
 * that are left are still issued; next() throws only once they are used up.
 */
export class RangeIdSource {
  /**
   * @param {object} options
   * @param {RangeAllocator} options.allocator
   * @param {string} options.serverId
   * @param {number} [options.prefetchFraction=0.1]
   * @param {number} [options.maxAttempts=3] allocator calls before giving up
   */
  constructor({ allocator, serverId, prefetchFraction = 0.1, maxAttempts = 3 }) {
    Object.assign(this, { allocator, serverId, prefetchFraction, maxAttempts });
    this.current = null;
    this.nextRange = null;
    this.prefetchAt = 0; // fetch the next range once this many ids are left
    this.cursor = 0;
    this.rangesFetched = 0;
    this.issuedCount = 0;
  }

  #fetch() {
    let lastError;
    for (let i = 0; i < this.maxAttempts; i++) {
      try {
        const r = this.allocator.allocate(this.serverId);
        this.rangesFetched++;
        return r;
      } catch (err) {
        lastError = err; // the failed attempt's range is simply never used
      }
    }
    throw new StoreUnavailableError(`no id range: ${lastError.message}`); // the service answers 503
  }

  /** @returns {bigint} the next unique id */
  next() {
    if (!this.current || this.cursor >= this.current.end) {
      this.current = this.nextRange ?? this.#fetch();
      this.nextRange = null;
      this.cursor = this.current.start;
      this.prefetchAt = this.allocator.rangeSize * this.prefetchFraction;
    }
    const id = this.cursor++;
    this.issuedCount++;
    const left = this.current.end - this.cursor;
    if (!this.nextRange && left <= this.prefetchAt) {
      try {
        this.nextRange = this.#fetch();
      } catch {
        // This id is good, so the request must not fail. Try again when half
        // of the rest is used, not on every call: an allocator in trouble
        // gets a few dozen calls, not thousands.
        this.prefetchAt = Math.floor(left / 2);
      }
    }
    return BigInt(id);
  }

  /**
   * Simulates the server dying: everything it had reserved but not issued
   * is lost. Those ids are never reissued (a gap, not a duplicate).
   * @returns {number} ids wasted
   */
  crash() {
    const wasted = (this.current ? this.current.end - this.cursor : 0) + (this.nextRange ? this.nextRange.end - this.nextRange.start : 0);
    this.current = null;
    this.nextRange = null;
    return wasted;
  }
}

/** 62^7: the number of 7-character base62 codes (about 3.5 trillion). */
export const CODE_SPACE_7 = 62 ** 7;

/**
 * Keyed permutation of [0, 62^length) built from a 4-round Feistel network
 * on 42 bits plus "cycle walking" (re-encrypt until the value falls inside
 * the domain). A bijection, so uniqueness of ids carries over to codes.
 */
export class FeistelCodec {
  /** @param {{key: string, length?: number}} options length 7 at most (42 bits) */
  constructor({ key, length = 7 }) {
    if (length > 7) throw new RangeError('FeistelCodec supports up to 7 characters');
    this.key = key;
    this.length = length;
    this.domain = 62 ** length;
    this.halfBits = Math.ceil(Math.ceil(Math.log2(this.domain)) / 2);
    this.mask = 2 ** this.halfBits - 1;
  }

  #round(i, half) {
    const h = createHmac('sha256', this.key).update(`${i}:${half}`).digest();
    return h.readUIntBE(0, 4) & this.mask;
  }

  #permute(x, decrypt) {
    const size = 2 ** this.halfBits;
    let left = Math.floor(x / size);
    let right = x % size;
    const order = decrypt ? [3, 2, 1, 0] : [0, 1, 2, 3];
    for (const i of order) {
      if (decrypt) [left, right] = [right ^ this.#round(i, left), left];
      else [left, right] = [right, left ^ this.#round(i, right)];
    }
    return left * size + right;
  }

  /** @param {bigint|number} id 0 <= id < 62^length @returns {string} fixed-length code */
  encode(id) {
    const n = Number(id);
    if (!Number.isSafeInteger(n) || n < 0 || n >= this.domain) throw new RangeError('id outside the code space');
    let x = n;
    do x = this.#permute(x, false);
    while (x >= this.domain);
    return base62.encode(x).padStart(this.length, '0');
  }

  /** @param {string} code @returns {number} the id */
  decode(code) {
    let x = Number(base62.decode(code));
    do x = this.#permute(x, true);
    while (x >= this.domain);
    return x;
  }
}

/** Adapts an id source and a codec to the `{next(): string}` code source UrlShortener takes. */
export function rangeCodes(source, codec) {
  return { kind: 'kgs', next: () => codec.encode(source.next()) };
}

/**
 * Hash and retry: code = first bits of SHA-256(attempt + url), as `length`
 * base62 characters. The same URL gets the same code (free dedup), but a
 * collision with a different URL is possible and costs a retry; with 7
 * characters the birthday bound says ~50% chance of at least one collision
 * after about 2.2M links, so retries are routine at scale.
 */
export class HashCodes {
  /** @param {{length?: number, maxAttempts?: number}} [options] */
  constructor({ length = 7, maxAttempts = 5 } = {}) {
    this.kind = 'hash';
    this.length = length;
    this.space = 62 ** length;
    this.maxAttempts = maxAttempts;
  }

  /** @param {string} url @param {number} attempt 0, 1, 2... @returns {string} */
  forUrl(url, attempt) {
    const h = createHash('sha256').update(`${attempt}\n${url}`).digest();
    return base62.encode(h.readUIntBE(0, 6) % this.space).padStart(this.length, '0');
  }
}

/**
 * Probability of at least one collision among n random codes in a space
 * of size m (birthday bound, 1 - e^(-n^2 / 2m)).
 * @param {number} n @param {number} m @returns {number}
 */
export function collisionProbability(n, m) {
  return 1 - Math.exp(-(n * n) / (2 * m));
}
