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

/** The largest capacity or refill rate whose milli-tokens a number still holds exactly. */
export const MAX_LIMIT = Math.floor(Number.MAX_SAFE_INTEGER / MILLI_PER_TOKEN);

/**
 * @typedef {object} RateLimitDecision
 * @property {boolean} allowed whether the request may proceed
 * @property {number} retryAfterMs 0 when allowed, else the wait until one token is there (rounded up)
 * @property {number} remaining whole tokens left after this request (0 when rejected)
 */

function checkLimits(capacity, refillPerSecond) {
  for (const limit of [capacity, refillPerSecond]) {
    if (!Number.isInteger(limit) || limit < 1 || limit > MAX_LIMIT) {
      throw new RangeError(`capacity and refillPerSecond must be integers from 1 to ${MAX_LIMIT}`);
    }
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

/**
 * Runnable demo: a token bucket per API key (capacity 3, refill 1 token per
 * second). A burst of four calls lets three through and tells the fourth
 * when to retry; after 500 ms half a token is back, after 1000 ms a whole
 * one. Each key has its own bucket, and a partner key gets a larger
 * override. A fake clock replaces waiting. Ends with the input errors.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/ratelimiter/rate-limiter.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Rate Limiter: token bucket per API key ==');
  let t = 0;
  const limiter = new RateLimiter({ capacity: 3, refillPerSecond: 1, now: () => t });
  const call = (key) => {
    const { allowed, retryAfterMs, remaining } = limiter.tryAcquire(key);
    // A real API answers a denied call with 429 and a Retry-After header.
    return allowed ? `200 (remaining ${remaining})` : `429 retry after ${retryAfterMs} ms`;
  };
  for (let i = 1; i <= 4; i += 1) console.log(`t=0 free-key call ${i} -> ${call('free-key')}`);
  console.log(`t=0 other-key call 1 -> ${call('other-key')} (separate bucket)`);
  t = 500;
  console.log(`t=500 free-key -> ${call('free-key')}`);
  t = 1000;
  console.log(`t=1000 free-key -> ${call('free-key')}`);
  // A long idle period refills only up to capacity, never beyond.
  t = 60_000;
  const burst = [1, 2, 3, 4].map(() => call('free-key'));
  console.log(`t=60000 free-key burst of 4 -> ${burst.join(', ')}`);
  limiter.setOverride('partner-key', 100, 50);
  console.log(`setOverride('partner-key', 100, 50); limitsFor -> ${JSON.stringify(limiter.limitsFor('partner-key'))}, call -> ${call('partner-key')}`);
  try {
    limiter.tryAcquire('');
  } catch (err) {
    console.log(`tryAcquire('') -> error: ${err.name}: ${err.message}`);
  }
  try {
    new RateLimiter({ capacity: 0, refillPerSecond: 1 });
  } catch (err) {
    console.log(`new RateLimiter({ capacity: 0 }) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
