/**
 * Circuit Breaker pattern: stop calling a failing dependency for a while so
 * it can recover, and fail fast instead of piling up slow, doomed calls.
 *
 *  CLOSED    calls pass through; consecutive failures are counted.
 *            `failureThreshold` failures in a row -> OPEN.
 *            A success resets the count.
 *  OPEN      calls are rejected immediately with {@link CircuitOpenError}
 *            until `resetTimeoutMs` has passed since the circuit opened.
 *  HALF_OPEN the first call after the timeout is a trial: success -> CLOSED,
 *            failure -> OPEN again (with a fresh timeout).
 *
 * The OPEN -> HALF_OPEN move happens lazily, on the next call, so there are
 * no timers to clean up. Time comes from an injected `now()` function, which
 * makes the breaker fully deterministic in tests
 * (`fixtures/regression/circuitbreaker.json`).
 *
 * @module microservices/circuitbreaker/circuit-breaker
 *
 * @author Animesh Kumar Dubey
 */

/** Breaker states. */
export const CircuitState = Object.freeze({
  CLOSED: 'CLOSED',
  OPEN: 'OPEN',
  HALF_OPEN: 'HALF_OPEN',
});

/**
 * Thrown (as a rejection) when the breaker refuses a call. Carries
 * `statusCode = 503` so an API gateway can map it to "Service Unavailable".
 */
export class CircuitOpenError extends Error {
  /** @param {number} retryAfterMs how long until a trial call is allowed */
  constructor(retryAfterMs) {
    super(`circuit is open; retry after ${retryAfterMs} ms`);
    this.name = 'CircuitOpenError';
    this.statusCode = 503;
    this.retryAfterMs = retryAfterMs;
  }
}

/** The breaker. */
export class CircuitBreaker {
  #state = CircuitState.CLOSED;
  #failures = 0;
  #openedAt = 0;
  #period = 0;
  #threshold;
  #timeoutMs;
  #now;

  /**
   * @param {object} options
   * @param {number} options.failureThreshold consecutive failures that open the circuit (>= 1)
   * @param {number} options.resetTimeoutMs how long to stay OPEN before a trial (>= 0)
   * @param {() => number} [options.now] clock in milliseconds; defaults to Date.now
   */
  constructor({ failureThreshold, resetTimeoutMs, now = Date.now }) {
    if (!Number.isInteger(failureThreshold) || failureThreshold < 1) {
      throw new RangeError('failureThreshold must be a positive integer');
    }
    if (!Number.isInteger(resetTimeoutMs) || resetTimeoutMs < 0) {
      throw new RangeError('resetTimeoutMs must be a non-negative integer');
    }
    this.#threshold = failureThreshold;
    this.#timeoutMs = resetTimeoutMs;
    this.#now = now;
  }

  /** @returns {string} current state name (OPEN stays OPEN until the next call) */
  get state() {
    return this.#state;
  }

  /** @returns {number} consecutive failures counted while CLOSED */
  get failureCount() {
    return this.#failures;
  }

  /**
   * Runs `operation` through the breaker.
   *
   * While HALF_OPEN, only one trial may be in flight. Without this rule, a
   * burst of concurrent requests would all hit the recovering service at
   * once, which is exactly what the breaker exists to prevent.
   *
   * A call that started before the last state change no longer counts when
   * it finishes: a slow old success must not close an open breaker.
   *
   * @template T
   * @param {() => T | Promise<T>} operation the protected call
   * @returns {Promise<T>} its result
   * @throws {CircuitOpenError} when the call is rejected without running
   * @throws {unknown} whatever `operation` throws (after it is counted)
   */
  async call(operation) {
    const period = this.#beforeCall();
    try {
      const result = await operation();
      this.#onSuccess(period);
      return result;
    } catch (err) {
      this.#onFailure(period);
      throw err;
    }
  }

  /** Lets a call through and returns the current period; throws when it may not run. */
  #beforeCall() {
    if (this.#state === CircuitState.HALF_OPEN) {
      throw new CircuitOpenError(0); // the trial is still running
    }
    if (this.#state === CircuitState.OPEN) {
      const elapsed = this.#now() - this.#openedAt;
      if (elapsed < this.#timeoutMs) {
        throw new CircuitOpenError(this.#timeoutMs - elapsed);
      }
      this.#enter(CircuitState.HALF_OPEN); // this call is the trial
    }
    return this.#period;
  }

  #onSuccess(period) {
    if (period !== this.#period) return; // started before the breaker changed state: old news
    this.#failures = 0;
    if (this.#state === CircuitState.HALF_OPEN) this.#enter(CircuitState.CLOSED);
  }

  #onFailure(period) {
    if (period !== this.#period) return;
    if (this.#state === CircuitState.CLOSED) {
      this.#failures += 1;
      if (this.#failures < this.#threshold) return;
    }
    // Threshold reached, or the trial failed: OPEN with a fresh timeout.
    this.#enter(CircuitState.OPEN);
    this.#openedAt = this.#now();
  }

  #enter(state) {
    this.#state = state;
    this.#period += 1; // outcomes of calls let through in an earlier period no longer count
  }
}

/**
 * Runnable demo: a breaker with `failureThreshold: 3` and
 * `resetTimeoutMs: 1000` protects a flaky dependency. Three failures open it,
 * calls are then rejected fast with `CircuitOpenError` (status 503) without
 * touching the dependency, and after the timeout one trial call (half-open)
 * either closes it again or re-opens it. A fake clock replaces waiting.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/circuitbreaker/circuit-breaker.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Circuit Breaker: CLOSED / OPEN / HALF_OPEN ==');
  let now = 0;
  let healthy = false;
  let backendCalls = 0;
  const backend = async () => {
    backendCalls += 1;
    if (!healthy) throw new Error('connection refused');
    return 'pong';
  };
  const breaker = new CircuitBreaker({ failureThreshold: 3, resetTimeoutMs: 1000, now: () => now });
  const attempt = async (label) => {
    try {
      const value = await breaker.call(backend);
      console.log(`${label} -> ${value}; state ${breaker.state}, backend calls ${backendCalls}`);
    } catch (err) {
      const extra = err instanceof CircuitOpenError ? ` (status ${err.statusCode}, retryAfterMs ${err.retryAfterMs})` : '';
      console.log(`${label} -> error: ${err.name}: ${err.message}${extra}; state ${breaker.state}, failures ${breaker.failureCount}, backend calls ${backendCalls}`);
    }
  };
  for (let i = 1; i <= 3; i += 1) await attempt(`t=0 call ${i}`);
  // Open: rejected immediately, the backend is not called at all.
  now = 400;
  await attempt('t=400 call');
  now = 1000;
  // The timeout has passed: one trial runs, fails, and the breaker re-opens.
  await attempt('t=1000 trial (still down)');
  healthy = true;
  now = 1500;
  await attempt('t=1500 call (backend recovered, breaker still open)');
  now = 2000;
  await attempt('t=2000 trial (backend up)');
  await attempt('t=2000 call');
  try {
    new CircuitBreaker({ failureThreshold: 0, resetTimeoutMs: 10 });
  } catch (err) {
    console.log(`new CircuitBreaker({ failureThreshold: 0 }) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
