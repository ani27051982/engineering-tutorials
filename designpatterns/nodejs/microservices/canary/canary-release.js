/**
 * Canary release: a new version gets a growing share of users and is rolled
 * back automatically when its error rate is too high.
 *
 * Users are split by {@link stableBucket} of their id: a user is on the
 * canary when their bucket is below the current percentage. The buckets
 * never change, so a user keeps their version from request to request, and a
 * user who saw the canary at 5 % still sees it at 25 % (the canary group only
 * grows).
 *
 * The percentage moves through {@link CANARY_STAGES} with `promote()`. Each
 * stage starts with fresh metrics; when the canary's error rate in the stage
 * exceeds `thresholdPerMille` (after at least `minRequests` canary requests)
 * the release rolls back to 0 % by itself. The rate is compared in integers,
 * `errors * 1000 > threshold * requests`, so there is no division and no
 * rounding. Behaviour matches `fixtures/regression/canary.json`.
 *
 * @module microservices/canary/canary-release
 *
 * @author Animesh Kumar Dubey
 */

import { stableBucket } from './stable-hash.js';

export { fnv1a32, stableBucket } from './stable-hash.js';

/** Percentages a release moves through, in order. */
export const CANARY_STAGES = Object.freeze([1, 5, 25, 50, 100]);
/** Name of the current version. */
export const STABLE = 'stable';
/** Name of the new version. */
export const CANARY = 'canary';

/** Lifecycle of one release (values match the fixtures). */
export const CanaryState = Object.freeze({
  PENDING: 'PENDING',
  RUNNING: 'RUNNING',
  COMPLETE: 'COMPLETE',
  ROLLED_BACK: 'ROLLED_BACK',
});

/** Invalid settings, an unknown version, or a step the current state forbids. */
export class CanaryError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'CanaryError';
  }
}

/** Requests and failed requests (status >= 500 or a thrown error) of one version. Immutable. */
export class VersionMetrics {
  /**
   * @param {number} requests
   * @param {number} errors
   */
  constructor(requests, errors) {
    this.requests = requests;
    this.errors = errors;
    Object.freeze(this);
  }
}

/**
 * @callback Handler
 * @param {{method?: string, path: string, headers?: Record<string, string>, body?: string}} request
 * @returns {{status: number, headers?: Record<string, string>, body?: string}
 *   | Promise<{status: number, headers?: Record<string, string>, body?: string}>}
 */

/** Routes users between `stable` and `canary` and watches the canary. */
export class CanaryRelease {
  /** @type {Record<string, Handler>} */
  #handlers;
  #threshold;
  #minRequests;
  #percent = 0;
  #state = CanaryState.PENDING;
  /** @type {Record<string, {requests: number, errors: number}>} cumulative, per version */
  #totals = { [STABLE]: { requests: 0, errors: 0 }, [CANARY]: { requests: 0, errors: 0 } };
  /** The canary's outcomes in the current stage: what the rollback rule judges. */
  #stage = { requests: 0, errors: 0 };

  /**
   * Creates a PENDING release at 0 %.
   * @param {Handler} stable the current version
   * @param {Handler} canary the new version
   * @param {number} thresholdPerMille highest tolerated canary error rate, 0..1000 (50 = 5 %)
   * @param {number} [minRequests] canary requests needed in a stage before the rate is judged (>= 1)
   * @throws {CanaryError} for settings out of range
   */
  constructor(stable, canary, thresholdPerMille, minRequests = 1) {
    if (!Number.isInteger(thresholdPerMille) || thresholdPerMille < 0 || thresholdPerMille > 1000) {
      throw new CanaryError('thresholdPerMille must be an integer in 0..1000');
    }
    if (!Number.isInteger(minRequests) || minRequests < 1) {
      throw new CanaryError('minRequests must be an integer >= 1');
    }
    this.#handlers = { [STABLE]: stable, [CANARY]: canary };
    this.#threshold = thresholdPerMille;
    this.#minRequests = minRequests;
  }

  /** @returns {number} share of users (0..100) routed to the canary */
  percent() {
    return this.#percent;
  }

  /** @returns {string} a {@link CanaryState} value */
  state() {
    return this.#state;
  }

  /**
   * Moves to the next stage; stage metrics start again.
   * @returns {number} the new percentage
   * @throws {CanaryError} when the release is COMPLETE or ROLLED_BACK (start a new one)
   */
  promote() {
    if (this.#state === CanaryState.COMPLETE || this.#state === CanaryState.ROLLED_BACK) {
      throw new CanaryError(`cannot promote a release that is ${this.#state}`);
    }
    this.#percent = CANARY_STAGES.find((stage) => stage > this.#percent);
    this.#state = this.#percent === 100 ? CanaryState.COMPLETE : CanaryState.RUNNING;
    this.#stage = { requests: 0, errors: 0 };
    return this.#percent;
  }

  /**
   * Sends everybody back to stable.
   * @throws {CanaryError} when already rolled back
   */
  rollback() {
    if (this.#state === CanaryState.ROLLED_BACK) throw new CanaryError('already rolled back');
    this.#percent = 0;
    this.#state = CanaryState.ROLLED_BACK;
  }

  /**
   * @param {string} userId
   * @returns {string} CANARY or STABLE for this user at the current percentage
   */
  route(userId) {
    return stableBucket(userId) < this.#percent ? CANARY : STABLE;
  }

  /**
   * Counts one outcome; a canary failure may roll the release back.
   * @param {string} version STABLE or CANARY
   * @param {boolean} ok false for a failed request
   * @throws {CanaryError} for an unknown version
   */
  record(version, ok) {
    const totals = this.#totalsOf(version);
    totals.requests += 1;
    totals.errors += ok ? 0 : 1;
    if (version !== CANARY) return; // stable errors are not the canary's fault
    this.#stage.requests += 1;
    this.#stage.errors += ok ? 0 : 1;
    const { requests, errors } = this.#stage;
    // Only a running release is judged: at 100 % the canary *is* the new stable.
    if (
      this.#state === CanaryState.RUNNING &&
      requests >= this.#minRequests &&
      errors * 1000 > this.#threshold * requests
    ) {
      this.rollback();
    }
  }

  /**
   * Routes the user, calls that version, records the outcome and returns the
   * response. A thrown error is recorded as a failure and answered with 502.
   * @param {string} userId
   * @param {{method?: string, path: string, headers?: Record<string, string>, body?: string}} request
   * @returns {Promise<{status: number, headers?: Record<string, string>, body?: string}>}
   */
  async serve(userId, request) {
    const version = this.route(userId);
    let response;
    try {
      response = await this.#handlers[version](request);
    } catch (err) {
      response = { status: 502, headers: {}, body: `${version} error: ${err?.message ?? err}` };
    }
    this.record(version, response.status < 500);
    return response;
  }

  /**
   * @param {string} version STABLE or CANARY
   * @returns {VersionMetrics} cumulative metrics of that version
   * @throws {CanaryError} for an unknown version
   */
  metrics(version) {
    const { requests, errors } = this.#totalsOf(version);
    return new VersionMetrics(requests, errors);
  }

  /** @returns {VersionMetrics} the canary's metrics in the current stage */
  stageMetrics() {
    return new VersionMetrics(this.#stage.requests, this.#stage.errors);
  }

  #totalsOf(version) {
    // Object.hasOwn, not `in`: "toString" must not count as a version.
    if (!Object.hasOwn(this.#totals, version)) {
      throw new CanaryError(`unknown version ${JSON.stringify(version)}`);
    }
    return this.#totals[version];
  }
}
