/**
 * Rate Limiter pattern: a token bucket per API key at the edge of a service.
 *
 * Each key owns a bucket of `capacity` tokens refilled at `refillPerSecond`
 * tokens per second. A request takes one token; with none left it is rejected
 * with `retryAfterMs` (the value behind HTTP 429 + Retry-After).
 *
 * Integer maths: buckets count milli-tokens (1 token = 1000), so refilling
 * `r` tokens/s is exactly `r` milli-tokens per ms. Nothing is divided and no
 * fraction is thrown away between requests. The clock is injected.
 * Behaviour matches `fixtures/regression/ratelimiter.json`.
 *
 * @module microservices/ratelimiter/rate-limiter
 *
 * @author Animesh Kumar Dubey
 */

const MILLI_PER_TOKEN = 1000;

/**
 * @typedef {object} RateLimitDecision
 * @property {boolean} allowed whether the request may proceed
 * @property {number} retryAfterMs 0 when allowed, else the wait until one token is there (rounded up)
 * @property {number} remaining whole tokens left after this request (0 when rejected)
 */

function checkLimits(capacity, refillPerSecond) {
  if (!Number.isSafeInteger(capacity) || capacity < 1 || !Number.isSafeInteger(refillPerSecond) || refillPerSecond < 1) {
    throw new RangeError('capacity and refillPerSecond must be integers >= 1');
  }
}

function checkKey(apiKey) {
  if (typeof apiKey !== 'string' || apiKey === '') throw new TypeError('apiKey must be a non-empty string');
}

/** Per-key token buckets with optional per-key limits. */
export class RateLimiter {
  #default;
  #now;
  #overrides = new Map();
  #buckets = new Map();

  /**
   * @param {object} options
   * @param {number} options.capacity bucket size in tokens, the largest burst (>= 1)
   * @param {number} options.refillPerSecond tokens added per second (>= 1)
   * @param {() => number} [options.now] clock in ms; defaults to Date.now
   */
  constructor({ capacity, refillPerSecond, now = Date.now }) {
    checkLimits(capacity, refillPerSecond);
    this.#default = { capacity, refillPerSecond };
    this.#now = now;
  }

  /**
   * @param {string} apiKey
   * @returns {{capacity: number, refillPerSecond: number}} the limits that apply to the key
   */
  limitsFor(apiKey) {
    return { ...(this.#overrides.get(apiKey) ?? this.#default) };
  }

  /**
   * Takes one token from the key's bucket if it has one (a new key starts full).
   * @param {string} apiKey non-empty client key
   * @returns {RateLimitDecision}
   */
  tryAcquire(apiKey) {
    checkKey(apiKey);
    const bucket = this.#refilled(apiKey);
    if (bucket.milliTokens >= MILLI_PER_TOKEN) {
      bucket.milliTokens -= MILLI_PER_TOKEN;
      return { allowed: true, retryAfterMs: 0, remaining: Math.floor(bucket.milliTokens / MILLI_PER_TOKEN) };
    }
    const deficit = MILLI_PER_TOKEN - bucket.milliTokens;
    // Round up: rounding down tells the client to come back 1 ms too early.
    return { allowed: false, retryAfterMs: Math.ceil(deficit / this.limitsFor(apiKey).refillPerSecond), remaining: 0 };
  }

  /**
   * Gives one key its own limits. An existing bucket is first refilled up to
   * now at the old rate, then clamped to the new capacity (never raised).
   * @param {string} apiKey
   * @param {number} capacity
   * @param {number} refillPerSecond
   */
  setOverride(apiKey, capacity, refillPerSecond) {
    checkKey(apiKey);
    checkLimits(capacity, refillPerSecond);
    const bucket = this.#buckets.has(apiKey) ? this.#refilled(apiKey) : null;
    this.#overrides.set(apiKey, { capacity, refillPerSecond });
    if (bucket) bucket.milliTokens = Math.min(bucket.milliTokens, capacity * MILLI_PER_TOKEN);
  }

  /** Returns the key's bucket, created full or topped up to now. */
  #refilled(apiKey) {
    const now = this.#now();
    const { capacity, refillPerSecond } = this.limitsFor(apiKey);
    const capMilli = capacity * MILLI_PER_TOKEN;
    let bucket = this.#buckets.get(apiKey);
    if (!bucket) {
      bucket = { milliTokens: capMilli, lastRefill: now };
      this.#buckets.set(apiKey, bucket);
      return bucket;
    }
    const elapsed = now - bucket.lastRefill;
    // A clock that jumps back must neither drain the bucket nor move lastRefill back.
    if (elapsed > 0) {
      bucket.milliTokens = Math.min(capMilli, bucket.milliTokens + elapsed * refillPerSecond);
      bucket.lastRefill = now;
    }
    return bucket;
  }
}
