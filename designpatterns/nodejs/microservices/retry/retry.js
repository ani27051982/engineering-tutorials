/**
 * Retry pattern with exponential backoff.
 *
 * A transient failure (a dropped connection, a 503) often succeeds a moment
 * later. Retrying immediately hammers a struggling service, so the wait
 * grows each time: `min(baseDelayMs * multiplier^i, maxDelayMs)` before
 * retry number i+1 (i = 0, 1, ...). There is no wait after the final
 * attempt: nobody would use its result.
 *
 * `sleep` is injected so tests run instantly and can record the delays
 * (`fixtures/regression/retry.json`). An optional `jitter` hook can spread
 * retries from many clients apart; it defaults to "no jitter" so behaviour is
 * deterministic.
 *
 * @module microservices/retry/retry
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when every attempt failed. `cause` is the last error. */
export class RetryExhaustedError extends Error {
  /**
   * @param {number} attempts how many times the operation ran
   * @param {unknown} lastError the final failure
   */
  constructor(attempts, lastError) {
    super(`gave up after ${attempts} attempt(s): ${lastError?.message ?? lastError}`, { cause: lastError });
    this.name = 'RetryExhaustedError';
    this.attempts = attempts;
  }
}

/**
 * Real sleeper based on a timer.
 * @param {number} ms
 * @returns {Promise<void>}
 */
export function realSleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * @typedef {object} RetryOptions
 * @property {number} maxAttempts total attempts including the first (>= 1)
 * @property {number} baseDelayMs delay before the first retry
 * @property {number} multiplier growth factor per retry (>= 1)
 * @property {number} maxDelayMs cap for any single delay
 * @property {(ms: number) => Promise<void> | void} [sleep] defaults to {@link realSleep}
 * @property {(delayMs: number, retryIndex: number) => number} [jitter] adjusts each delay; default identity
 * @property {(error: unknown) => boolean} [shouldRetry] return false for errors that will
 *   never succeed (e.g. 400 Bad Request) to fail fast; default retries everything
 */

/** Immutable retry policy: configuration plus the backoff formula. */
export class RetryPolicy {
  /** @param {RetryOptions} options */
  constructor({
    maxAttempts,
    baseDelayMs,
    multiplier,
    maxDelayMs,
    sleep = realSleep,
    jitter = (delayMs) => delayMs,
    shouldRetry = () => true,
  }) {
    if (!Number.isInteger(maxAttempts) || maxAttempts < 1) {
      throw new RangeError('maxAttempts must be a positive integer');
    }
    if (!(baseDelayMs >= 0) || !(multiplier >= 1) || !(maxDelayMs >= 0)) {
      throw new RangeError('delays must be non-negative and multiplier >= 1');
    }
    Object.assign(this, { maxAttempts, baseDelayMs, multiplier, maxDelayMs, sleep, jitter, shouldRetry });
    Object.freeze(this);
  }

  /**
   * Backoff before retry number `retryIndex + 1`.
   * @param {number} retryIndex 0 for the wait after the first failure
   * @returns {number} milliseconds, capped at maxDelayMs (before jitter)
   */
  delayFor(retryIndex) {
    if (this.baseDelayMs === 0) return 0; // 0 * Infinity would be NaN
    return Math.min(this.baseDelayMs * this.multiplier ** retryIndex, this.maxDelayMs);
  }

  /**
   * Runs `operation` until it succeeds or attempts run out.
   * @template T
   * @param {(attempt: number) => T | Promise<T>} operation receives the 1-based attempt number
   * @returns {Promise<T>}
   * @throws {RetryExhaustedError} when all attempts fail or `shouldRetry` says stop
   */
  async execute(operation) {
    for (let attempt = 1; ; attempt += 1) {
      try {
        return await operation(attempt);
      } catch (err) {
        if (attempt >= this.maxAttempts || !this.shouldRetry(err)) {
          throw new RetryExhaustedError(attempt, err);
        }
        const retryIndex = attempt - 1;
        await this.sleep(this.jitter(this.delayFor(retryIndex), retryIndex));
      }
    }
  }
}

/**
 * One-shot helper: `retry(op, options)` equals `new RetryPolicy(options).execute(op)`.
 * @template T
 * @param {(attempt: number) => T | Promise<T>} operation
 * @param {RetryOptions} options
 * @returns {Promise<T>}
 */
export function retry(operation, options) {
  return new RetryPolicy(options).execute(operation);
}

/**
 * Runnable demo: a `RetryPolicy` with exponential backoff (100 ms doubling,
 * capped at 300 ms) retries a dependency that fails twice before it
 * succeeds. The injected `sleep` only records the delays, so nothing really
 * waits. Then shows giving up after `maxAttempts`, an error that
 * `shouldRetry` marks as not worth retrying, and an invalid policy.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/retry/retry.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Retry: exponential backoff ==');
  const slept = [];
  const options = {
    maxAttempts: 4,
    baseDelayMs: 100,
    multiplier: 2,
    maxDelayMs: 300,
    sleep: async (ms) => {
      slept.push(ms);
    },
    // A 4xx means "your request is wrong": retrying cannot help.
    shouldRetry: (err) => !(err.statusCode >= 400 && err.statusCode < 500),
  };
  const policy = new RetryPolicy(options);
  console.log(`delayFor(0..3) -> ${[0, 1, 2, 3].map((i) => policy.delayFor(i)).join(', ')} ms (capped at maxDelayMs)`);
  const flaky = async (attempt) => {
    if (attempt < 3) throw new Error(`timeout on attempt ${attempt}`);
    return `ok on attempt ${attempt}`;
  };
  console.log(`execute(fails twice) -> ${await policy.execute(flaky)}; slept [${slept.join(', ')}]`);
  slept.length = 0;
  try {
    await policy.execute(async () => {
      throw new Error('service down');
    });
  } catch (err) {
    console.log(`execute(always fails) -> error: ${err.name}: ${err.message} (attempts ${err.attempts}); slept [${slept.join(', ')}]`);
  }
  slept.length = 0;
  try {
    await retry(async () => {
      const err = new Error('bad request');
      err.statusCode = 400;
      throw err;
    }, options);
  } catch (err) {
    console.log(`retry(400 error) -> error: ${err.name}: ${err.message} (attempts ${err.attempts}, slept ${slept.length} times)`);
  }
  try {
    new RetryPolicy({ ...options, maxAttempts: 0 });
  } catch (err) {
    console.log(`new RetryPolicy({ maxAttempts: 0 }) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
