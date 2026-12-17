/**
 * Health Check pattern: liveness vs readiness.
 *
 * - Liveness ("is this process broken? restart it") runs only the liveness
 *   probe, never the component checks: restarting every instance because the
 *   database is down fixes nothing and turns an outage into a restart storm.
 * - Readiness ("send me traffic?") runs every component check:
 *     any critical component DOWN -> DOWN      (HTTP 503)
 *     else any component DOWN     -> DEGRADED  (HTTP 200, keep serving)
 *     else                        -> UP        (HTTP 200)
 *
 * Each component's result is cached for `ttlMs` on the injected clock (reused
 * while `now - checkedAt < ttlMs`). A check that throws is DOWN with the error
 * message; it never breaks the endpoint. Checks may be async.
 * Behaviour matches `fixtures/regression/healthcheck.json`.
 *
 * @module microservices/healthcheck/health-check
 *
 * @author Animesh Kumar Dubey
 */

/** Statuses (the fixture spelling). */
export const HealthStatus = Object.freeze({ UP: 'UP', DEGRADED: 'DEGRADED', DOWN: 'DOWN' });

/**
 * @typedef {object} CheckResult
 * @property {string} status 'UP' or 'DOWN' (anything but UP counts as DOWN)
 * @property {string} details free text for operators
 */

/**
 * @typedef {object} ComponentHealth
 * @property {string} name
 * @property {string} status
 * @property {boolean} critical
 * @property {string} details
 */

/**
 * @typedef {object} HealthReport
 * @property {string} status 'UP' | 'DEGRADED' | 'DOWN'
 * @property {number} httpStatus 200 or 503
 * @property {Record<string, ComponentHealth>} components by name, sorted (empty for liveness)
 */

/**
 * A healthy result.
 * @param {string} [details] free text
 * @returns {CheckResult}
 */
export const up = (details = '') => ({ status: HealthStatus.UP, details });

/**
 * An unhealthy result.
 * @param {string} details why it is down
 * @returns {CheckResult}
 */
export const down = (details) => ({ status: HealthStatus.DOWN, details });

/** Runs one check; a throw or rejection is DOWN, and anything but UP counts as DOWN. */
async function run(check) {
  try {
    const result = await check();
    if (!result || result.status !== HealthStatus.UP) return down(result?.details ?? 'check returned nothing');
    return result;
  } catch (err) {
    return down(`check failed: ${err instanceof Error ? err.message : String(err)}`);
  }
}

/** Registry of component checks plus the liveness and readiness probes. */
export class HealthChecker {
  #now;
  #ttlMs;
  #livenessProbe;
  #components = new Map();

  /**
   * @param {object} options
   * @param {() => number} options.now clock in ms
   * @param {number} options.ttlMs how long a component's result is reused (0 = never)
   * @param {() => CheckResult | Promise<CheckResult>} [options.livenessProbe] default: always UP
   */
  constructor({ now, ttlMs, livenessProbe = () => up() }) {
    if (!Number.isInteger(ttlMs) || ttlMs < 0) throw new RangeError('ttlMs must be >= 0');
    this.#now = now;
    this.#ttlMs = ttlMs;
    this.#livenessProbe = livenessProbe;
  }

  /**
   * Adds a component.
   * @param {string} name unique, non-empty
   * @param {boolean} critical whether its DOWN makes the whole service DOWN
   * @param {() => CheckResult | Promise<CheckResult>} check
   */
  register(name, critical, check) {
    if (typeof name !== 'string' || name === '') throw new TypeError('name must be a non-empty string');
    if (this.#components.has(name)) throw new Error(`component '${name}' already registered`);
    this.#components.set(name, { critical, check, last: null, checkedAt: 0 });
  }

  /**
   * The liveness probe: never runs component checks, never cached.
   * @returns {Promise<HealthReport>}
   */
  async liveness() {
    const result = await run(this.#livenessProbe);
    return result.status === HealthStatus.UP
      ? { status: HealthStatus.UP, httpStatus: 200, components: {} }
      : { status: HealthStatus.DOWN, httpStatus: 503, components: {} };
  }

  /**
   * The readiness probe: every component (cached for the TTL), aggregated.
   * @returns {Promise<HealthReport>}
   */
  async readiness() {
    const now = this.#now();
    const components = {};
    let criticalDown = false;
    let anyDown = false;
    for (const name of [...this.#components.keys()].sort()) {
      const c = this.#components.get(name);
      if (c.last === null || now - c.checkedAt >= this.#ttlMs) {
        c.last = await run(c.check);
        c.checkedAt = now;
      }
      components[name] = { name, status: c.last.status, critical: c.critical, details: c.last.details };
      if (c.last.status === HealthStatus.DOWN) {
        anyDown = true;
        criticalDown ||= c.critical;
      }
    }
    if (criticalDown) return { status: HealthStatus.DOWN, httpStatus: 503, components };
    // DEGRADED still answers 200: the instance serves its core traffic.
    return { status: anyDown ? HealthStatus.DEGRADED : HealthStatus.UP, httpStatus: 200, components };
  }
}
