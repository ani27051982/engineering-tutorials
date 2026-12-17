/**
 * Strangler Fig pattern: replace a legacy system one route at a time.
 *
 * A `StranglerRouter` sits in front of both systems. Each routed path prefix
 * has a mode:
 *
 * - none: the legacy system answers (the default for everything);
 * - "migrated": the modern service answers;
 * - "shadow": legacy answers, but GETs are also sent to the modern service
 *   and differences are logged, so new code meets real traffic before anyone
 *   depends on it.
 *
 * Prefixes match on path-segment boundaries and the longest one wins, exactly
 * like the API gateway's route table. `rollback()` removes a prefix: legacy is
 * back at once. Behaviour matches `fixtures/regression/stranglerfig.json`.
 *
 * @module microservices/stranglerfig/strangler-router
 *
 * @author Animesh Kumar Dubey
 */

import { prefixMatches } from '../apigateway/api-gateway.js';

/** Name returned by `route()` for the legacy system. */
export const LEGACY = 'legacy';
/** Name returned by `route()` for the modern service. */
export const MODERN = 'modern';

/** How a routed prefix is served. */
export const RouteMode = Object.freeze({ SHADOW: 'shadow', MIGRATED: 'migrated' });

/** An invalid prefix or a migration step that does not fit the current state. */
export class StranglerError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'StranglerError';
  }
}

/**
 * @param {string} prefix
 * @returns {void}
 * @throws {StranglerError} unless the prefix starts with "/" and does not end with "/" (except "/")
 */
function check(prefix) {
  if (typeof prefix !== 'string' || !prefix.startsWith('/') || (prefix !== '/' && prefix.endsWith('/'))) {
    throw new StranglerError(`prefix must start with "/" and not end with "/": ${JSON.stringify(prefix)}`);
  }
}

/** Routes each request to the legacy system or the modern service. */
export class StranglerRouter {
  #legacy;
  #modern;
  /** @type {Map<string, string>} prefix -> RouteMode */
  #modes = new Map();
  /** @type {string[]} */
  #mismatches = [];

  /**
   * @param {(request: object) => object | Promise<object>} legacy the system being replaced
   * @param {(request: object) => object | Promise<object>} modern the replacement
   */
  constructor(legacy, modern) {
    this.#legacy = legacy;
    this.#modern = modern;
  }

  /**
   * Starts shadowing a prefix.
   * @param {string} prefix
   * @throws {StranglerError} if invalid or already routed
   */
  shadow(prefix) {
    check(prefix);
    if (this.#modes.has(prefix)) throw new StranglerError(`${prefix} is already ${this.#modes.get(prefix)}`);
    this.#modes.set(prefix, RouteMode.SHADOW);
  }

  /**
   * Sends a prefix to the modern service (from nothing or from shadow).
   * @param {string} prefix
   * @throws {StranglerError} if invalid or already migrated
   */
  migrate(prefix) {
    check(prefix);
    if (this.#modes.get(prefix) === RouteMode.MIGRATED) throw new StranglerError(`${prefix} is already migrated`);
    this.#modes.set(prefix, RouteMode.MIGRATED);
  }

  /**
   * Forgets a prefix so that legacy serves it again.
   * @param {string} prefix
   * @throws {StranglerError} if the prefix is not routed
   */
  rollback(prefix) {
    if (!this.#modes.delete(prefix)) throw new StranglerError(`${prefix} is not migrated or shadowed`);
  }

  /**
   * @param {string} path
   * @returns {string | null} the mode of the longest matching prefix
   */
  #modeFor(path) {
    let best = null;
    let bestLength = -1;
    for (const [prefix, mode] of this.#modes) {
      // prefixMatches compares whole segments: "/orders" must not capture "/ordersx".
      if (prefixMatches(prefix, path) && prefix.length > bestLength) {
        best = mode;
        bestLength = prefix.length;
      }
    }
    return best;
  }

  /**
   * Who answers a path (shadowed paths are answered by legacy).
   * @param {string} path
   * @returns {string} MODERN or LEGACY
   */
  route(path) {
    return this.#modeFor(path) === RouteMode.MIGRATED ? MODERN : LEGACY;
  }

  /**
   * Serves the request; in shadow mode a GET is also compared with the modern answer.
   * @param {{method?: string, path: string, headers?: object, body?: string}} request
   * @returns {Promise<{status: number, headers?: object, body: string}>}
   */
  async handle(request) {
    const mode = this.#modeFor(request.path);
    if (mode === RouteMode.MIGRATED) return this.#modern(request);
    const response = await this.#legacy(request);
    // Shadowing a write would perform it twice (two orders, two charges).
    if (mode === RouteMode.SHADOW && (request.method ?? 'GET') === 'GET') {
      await this.#compare(request, response);
    }
    return response;
  }

  async #compare(request, legacy) {
    let modernText;
    let same;
    try {
      const modern = await this.#modern(request);
      modernText = `${modern.status}:${modern.body}`;
      same = modern.status === legacy.status && modern.body === legacy.body;
    } catch {
      // A broken shadow must never affect the user.
      modernText = 'error';
      same = false;
    }
    if (!same) {
      this.#mismatches.push(
        `${request.method ?? 'GET'} ${request.path} legacy=${legacy.status}:${legacy.body} modern=${modernText}`,
      );
    }
  }

  /** @returns {string[]} shadow differences, oldest first (a copy) */
  mismatches() {
    return [...this.#mismatches];
  }

  /** @returns {string[]} "<prefix>=<mode>" for every routed prefix, sorted by prefix */
  routes() {
    return [...this.#modes.keys()].sort().map((prefix) => `${prefix}=${this.#modes.get(prefix)}`);
  }
}

/**
 * Runnable demo: routes start on the legacy monolith. `/orders` is first
 * shadowed (legacy answers, the new service is called on GETs only and any
 * difference is recorded), then migrated to the new service, then rolled
 * back with one call. A longer prefix can be migrated on its own, and
 * matching respects path segments. Ends with invalid and conflicting route
 * changes.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/stranglerfig/strangler-router.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Strangler Fig: shadow, migrate, rollback per route ==');
  let modernCalls = 0;
  const router = new StranglerRouter(
    ({ path }) => ({ status: 200, body: `legacy:${path}` }),
    ({ path }) => {
      modernCalls += 1;
      // The new service still disagrees with legacy about order 2.
      return { status: 200, body: path.endsWith('/2') ? 'modern:different' : `legacy:${path}` };
    },
  );
  const send = async (method, path) => {
    const res = await router.handle({ method, path });
    console.log(`${method} ${path} -> ${res.body} (route ${router.route(path)}, modern calls ${modernCalls})`);
  };
  await send('GET', '/orders/1');
  router.shadow('/orders');
  console.log(`shadow('/orders') -> routes [${router.routes().join(', ')}]`);
  await send('GET', '/orders/1');
  await send('GET', '/orders/2');
  // A shadowed write is not sent to the new service: it would happen twice.
  await send('POST', '/orders');
  console.log(`mismatches() -> ${JSON.stringify(router.mismatches())}`);
  router.migrate('/orders');
  await send('GET', '/orders/1');
  console.log(`route('/ordersx') -> ${router.route('/ordersx')} (whole segments only)`);
  router.rollback('/orders');
  console.log(`rollback('/orders') -> route('/orders/1') ${router.route('/orders/1')}`);
  router.migrate('/orders/reports');
  console.log(`migrate('/orders/reports') -> /orders/reports/q1 ${router.route('/orders/reports/q1')}, /orders/9 ${router.route('/orders/9')}`);
  const attempts = [
    ["migrate('/orders/reports') again", () => router.migrate('/orders/reports')],
    ["rollback('/users')", () => router.rollback('/users')],
    ["shadow('orders/')", () => router.shadow('orders/')],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
}

if (process.argv[1] === import.meta.filename) main();
