/**
 * Timeout pattern: never wait longer than the answer is worth.
 *
 * - Per-call timeout ({@link TimeLimiter}): a downstream call gets at most
 *   `timeoutMs`; after that the caller stops waiting ({@link CallTimeoutError}).
 * - Deadline propagation ({@link Deadline}): the whole request has a budget;
 *   each call is given only what is left of it, and once nothing is left no
 *   further call is made ({@link DeadlineExceededError}). Without this, three
 *   calls with a 1000 ms timeout each could keep a 1000 ms request busy for
 *   three seconds.
 *
 * A downstream is any `(timeoutMs) => value | Promise<value>` that promises
 * not to take longer than `timeoutMs`. {@link SimulatedDownstream} is the
 * in-process stand-in: it "takes" a known time on a {@link ManualClock}.
 * Everything runs on the injected clock; nothing waits on a real timer.
 * Behaviour matches `fixtures/regression/timeout.json`.
 *
 * @module microservices/timeout/timeout
 *
 * @author Animesh Kumar Dubey
 */

/** A call did not answer within its timeout. `statusCode = 504`. */
export class CallTimeoutError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'CallTimeoutError';
    this.statusCode = 504;
  }
}

/** The request budget was spent, so the call was not made. `statusCode = 504`. */
export class DeadlineExceededError extends Error {
  constructor() {
    super('request budget spent; call not made');
    this.name = 'DeadlineExceededError';
    this.statusCode = 504;
  }
}

/** A millisecond clock moved by hand. Pass `clock.now` wherever a clock is expected. */
export class ManualClock {
  #t;

  /** @param {number} [startMs] initial time */
  constructor(startMs = 0) {
    this.#t = startMs;
    this.now = this.now.bind(this);
  }

  /** @returns {number} current time in ms */
  now() {
    return this.#t;
  }

  /** @param {number} ms milliseconds to move forward */
  advance(ms) {
    this.#t += ms;
  }

  /** @param {number} ms the new absolute time */
  set(ms) {
    this.#t = ms;
  }
}

/** A fake network call that takes `durationMs` on a {@link ManualClock}. */
export class SimulatedDownstream {
  /**
   * @param {ManualClock} clock the simulation clock
   * @param {number} durationMs how long the call takes (>= 0)
   * @param {unknown} value what it answers
   */
  constructor(clock, durationMs, value) {
    if (!Number.isInteger(durationMs) || durationMs < 0) throw new RangeError('durationMs must be >= 0');
    this.clock = clock;
    this.durationMs = durationMs;
    this.value = value;
    this.calls = 0;
    this.call = this.call.bind(this);
  }

  /**
   * Takes `min(durationMs, timeoutMs)`; past the timeout the caller stopped waiting.
   * @param {number} timeoutMs
   * @returns {unknown} the value
   * @throws {CallTimeoutError} when `durationMs > timeoutMs`
   */
  call(timeoutMs) {
    this.calls += 1;
    if (this.durationMs > timeoutMs) {
      this.clock.advance(timeoutMs);
      throw new CallTimeoutError(`no answer within ${timeoutMs} ms`);
    }
    this.clock.advance(this.durationMs);
    return this.value;
  }
}

/** Runs one downstream call with a timeout and enforces it afterwards. */
export class TimeLimiter {
  #now;

  /** @param {() => number} now clock in ms, used to measure calls */
  constructor(now) {
    this.#now = now;
  }

  /**
   * A downstream that answers after its timeout broke its promise: the late
   * answer is discarded. Finishing exactly at the timeout is in time.
   * @template T
   * @param {number} timeoutMs the most the call may take (>= 1)
   * @param {(timeoutMs: number) => T | Promise<T>} downstream
   * @returns {Promise<T>}
   * @throws {CallTimeoutError}
   */
  async call(timeoutMs, downstream) {
    if (!Number.isInteger(timeoutMs) || timeoutMs < 1) throw new RangeError('timeoutMs must be >= 1');
    const started = this.#now();
    const value = await downstream(timeoutMs);
    const elapsed = this.#now() - started;
    if (elapsed > timeoutMs) {
      throw new CallTimeoutError(`answered after ${elapsed} ms, timeout was ${timeoutMs} ms`);
    }
    return value;
  }
}

/** A request budget that starts when the object is created. */
export class Deadline {
  #now;
  #limiter;

  /**
   * @param {() => number} now clock in ms
   * @param {number} budgetMs the request's budget (>= 0)
   */
  constructor(now, budgetMs) {
    if (!Number.isInteger(budgetMs) || budgetMs < 0) throw new RangeError('budgetMs must be >= 0');
    this.#now = now;
    this.#limiter = new TimeLimiter(now);
    this.expiresAt = now() + budgetMs;
  }

  /** @returns {number} budget left, never negative */
  remainingMs() {
    return Math.max(0, this.expiresAt - this.#now());
  }

  /** @returns {boolean} true once nothing is left */
  isExpired() {
    return this.remainingMs() === 0;
  }

  /**
   * Calls `downstream` with `min(remaining budget, timeoutMs)` as its timeout.
   * @template T
   * @param {(timeoutMs: number) => T | Promise<T>} downstream
   * @param {number} [timeoutMs] optional per-call cap (>= 1)
   * @returns {Promise<T>}
   * @throws {DeadlineExceededError} when no budget is left (downstream not called)
   * @throws {CallTimeoutError} when the call used up its timeout
   */
  async call(downstream, timeoutMs) {
    if (timeoutMs !== undefined && (!Number.isInteger(timeoutMs) || timeoutMs < 1)) {
      throw new RangeError('timeoutMs must be >= 1');
    }
    const remaining = this.remainingMs();
    if (remaining === 0) throw new DeadlineExceededError();
    return this.#limiter.call(timeoutMs === undefined ? remaining : Math.min(remaining, timeoutMs), downstream);
  }
}

/**
 * Runnable demo: a `TimeLimiter` gives one downstream call 500 ms; a fast
 * service answers, a slow one is cut off with `CallTimeoutError`. Then a
 * 1000 ms `Deadline` is shared by a chain of calls: each call gets only the
 * time that is left, and once the budget is spent the next call is not made
 * at all (`DeadlineExceededError`). Simulated services advance a
 * `ManualClock`, so nothing really waits.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/timeout/timeout.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Timeout: time limiter and request deadline ==');
  const clock = new ManualClock();
  const limiter = new TimeLimiter(clock.now);
  const fast = new SimulatedDownstream(clock, 200, 'fast answer');
  const slow = new SimulatedDownstream(clock, 900, 'slow answer');
  console.log(`limiter.call(500, fast 200 ms) -> ${await limiter.call(500, fast.call)} (clock ${clock.now()} ms)`);
  try {
    await limiter.call(500, slow.call);
  } catch (err) {
    // The caller gives up at the timeout instead of waiting the full 900 ms.
    console.log(`limiter.call(500, slow 900 ms) -> error: ${err.name}: ${err.message} (status ${err.statusCode}, clock ${clock.now()} ms)`);
  }

  clock.set(0);
  const deadline = new Deadline(clock.now, 1000);
  const pricing = new SimulatedDownstream(clock, 600, 'price 1999');
  const inventory = new SimulatedDownstream(clock, 700, 'stock 4');
  const shipping = new SimulatedDownstream(clock, 10, 'ship tomorrow');
  console.log(`deadline 1000 ms, pricing (600 ms) -> ${await deadline.call(pricing.call)}; remaining ${deadline.remainingMs()} ms`);
  try {
    // Only 400 ms are left, and the per-call cap of 300 ms is smaller still.
    await deadline.call(inventory.call, 300);
  } catch (err) {
    console.log(`inventory (700 ms, cap 300) -> error: ${err.name}: ${err.message}; remaining ${deadline.remainingMs()} ms`);
  }
  clock.advance(200);
  console.log(`after 200 ms more -> expired ${deadline.isExpired()}`);
  try {
    await deadline.call(shipping.call);
  } catch (err) {
    console.log(`shipping -> error: ${err.name}: ${err.message} (shipping calls made: ${shipping.calls})`);
  }
  try {
    await limiter.call(0, fast.call);
  } catch (err) {
    console.log(`limiter.call(0, ...) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
