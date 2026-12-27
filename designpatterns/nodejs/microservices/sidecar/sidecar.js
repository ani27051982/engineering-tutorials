/**
 * Sidecar pattern: cross-cutting concerns in a proxy deployed next to the
 * application, not in it.
 *
 * The application handler knows only its business. A `Sidecar` receives every
 * request first and adds what every service needs: a credential from its
 * configuration, a request id, one retry of a failed GET, and per-route
 * metrics. Because those concerns live outside the app, `reconfigure()`
 * changes them while the very same app keeps serving. In Kubernetes the
 * sidecar is a second container in the pod (Envoy, Linkerd's proxy); here it
 * is an object wrapping a handler.
 *
 * Behaviour matches `fixtures/regression/sidecar.json`.
 *
 * @module microservices/sidecar/sidecar
 *
 * @author Animesh Kumar Dubey
 */

import { REQUEST_ID_HEADER, sequentialIds } from '../apigateway/api-gateway.js';
import { isValidCorrelationId } from '../correlationid/correlation-id.js';

/** Header carrying the platform credential (lower case, like every header here). */
export const AUTHORIZATION_HEADER = 'authorization';

/** What the platform controls, separately from the app. Immutable. */
export class SidecarConfig {
  /**
   * @param {object} [options]
   * @param {string} [options.authToken] sent as `authorization: Bearer <token>`; "" = none
   * @param {boolean} [options.retryIdempotent] retry a failed GET once
   */
  constructor({ authToken = '', retryIdempotent = true } = {}) {
    this.authToken = authToken;
    this.retryIdempotent = retryIdempotent;
    Object.freeze(this);
  }
}

/**
 * Returns a copy of `headers` without `name`, compared case-insensitively.
 * @param {Record<string, string>} headers
 * @param {string} name
 * @returns {Record<string, string>}
 */
function without(headers, name) {
  return Object.fromEntries(Object.entries(headers).filter(([k]) => k.toLowerCase() !== name));
}

/**
 * Case-insensitive header lookup: a client may send "X-Request-Id".
 * @param {Record<string, string>} headers
 * @param {string} name lower-case name
 * @returns {string | undefined}
 */
function header(headers, name) {
  return Object.entries(headers).find(([k]) => k.toLowerCase() === name)?.[1];
}

/**
 * The caller chooses the path. Written raw, "/x\nreq-9 GET /admin -> 200"
 * would add a line to the log that no request ever made.
 * @param {string} text
 * @returns {string} text with spaces and control characters as %XX
 */
function logSafe(text) {
  return text.replace(/[\x00-\x20\x7f]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase().padStart(2, '0')}`);
}

/** A proxy that adds auth, request ids, one GET retry and metrics to an app. */
export class Sidecar {
  #app;
  #config;
  #nextId;
  /** @type {Map<string, {count: number, errors: number}>} */
  #metrics = new Map();
  /** @type {string[]} */
  #log = [];

  /**
   * @param {(request: object) => object | Promise<object>} app the application handler; never modified
   * @param {SidecarConfig} [config] the initial configuration (default: no token, GET retries on)
   * @param {{idGenerator?: () => string}} [options] makes ids for requests without one ("req-1", ...)
   */
  constructor(app, config = new SidecarConfig(), { idGenerator = sequentialIds() } = {}) {
    if (typeof app !== 'function') {
      throw new TypeError('app must be a function');
    }
    this.#app = app;
    this.#config = config;
    this.#nextId = idGenerator;
  }

  /** @returns {SidecarConfig} the configuration in force */
  config() {
    return this.#config;
  }

  /**
   * Replaces the configuration; later requests use it, the app is untouched.
   * @param {SidecarConfig} config
   */
  reconfigure(config) {
    this.#config = config;
  }

  /**
   * Forwards the request to the app with the configured concerns. Never
   * rejects: a crash in the app becomes `502 app error: <message>`.
   * @param {{method?: string, path: string, headers?: Record<string, string>, body?: string}} request
   * @returns {Promise<{status: number, headers: Record<string, string>, body: string}>}
   */
  async handle(request) {
    // Read the config once so one request never sees half of a reconfigure.
    const config = this.#config;
    const method = request.method ?? 'GET';
    const incoming = request.headers ?? {};
    const callerId = header(incoming, REQUEST_ID_HEADER);
    const requestId = isValidCorrelationId(callerId) ? callerId : this.#nextId();
    let headers = { ...without(incoming, REQUEST_ID_HEADER), [REQUEST_ID_HEADER]: requestId };
    if (config.authToken) {
      // The platform owns the credential, so it replaces whatever the caller sent.
      headers = { ...without(headers, AUTHORIZATION_HEADER), [AUTHORIZATION_HEADER]: `Bearer ${config.authToken}` };
    }
    const forwarded = { ...request, method, headers };

    // Only GET is retried: retrying a POST that failed after the app acted would do it twice.
    const maxAttempts = config.retryIdempotent && method === 'GET' ? 2 : 1;
    let attempts = 0;
    let response;
    do {
      attempts += 1;
      response = await this.#callApp(forwarded);
    } while (response.status >= 500 && attempts < maxAttempts);

    const route = `${method} ${request.path}`;
    const counters = this.#metrics.get(route) ?? { count: 0, errors: 0 };
    counters.count += 1;
    if (response.status >= 500) counters.errors += 1;
    this.#metrics.set(route, counters);
    this.#log.push(`${requestId} ${logSafe(method)} ${logSafe(request.path)} -> ${response.status} attempts=${attempts}`);
    return {
      status: response.status,
      headers: { ...without(response.headers ?? {}, REQUEST_ID_HEADER), [REQUEST_ID_HEADER]: requestId },
      body: response.body ?? '',
    };
  }

  async #callApp(request) {
    try {
      return await this.#app(request);
    } catch (err) {
      return { status: 502, headers: {}, body: `app error: ${err?.message ?? err}` };
    }
  }

  /**
   * Counters per "<METHOD> <path>", sorted by route.
   * @returns {Array<{route: string, count: number, errors: number}>}
   */
  metrics() {
    return [...this.#metrics.entries()]
      .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
      .map(([route, { count, errors }]) => ({ route, count, errors }));
  }

  /**
   * One line per request: "<id> <METHOD> <path> -> <status> attempts=<n>".
   * @returns {string[]} a copy
   */
  log() {
    return [...this.#log];
  }
}

/**
 * Runnable demo: a small orders app knows nothing about auth tokens,
 * request ids, retries or metrics; the sidecar wrapped around it adds all
 * four. Shows the injected token replacing the caller's, a request id being
 * created or kept, a GET retried once after a 503 while a POST is not, an
 * app crash turned into a 502, and a token rotation through `reconfigure`
 * without touching the app. Ends with the per-route metrics and the log.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/sidecar/sidecar.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Sidecar: auth, request ids, GET retry, metrics ==');
  let failuresLeft = 0;
  const ordersApp = (request) => {
    if (request.path === '/crash') throw new Error('null pointer');
    if (failuresLeft > 0) {
      failuresLeft -= 1;
      return { status: 503, body: 'busy' };
    }
    return { status: 200, body: `${request.method} ${request.path} as ${request.headers.authorization}` };
  };
  const sidecar = new Sidecar(ordersApp, new SidecarConfig({ authToken: 's3cret' }));
  const send = async (label, request) => {
    const res = await sidecar.handle(request);
    console.log(`${label} -> ${res.status} [${res.headers['x-request-id']}] ${res.body}`);
  };
  await send('GET /orders', { method: 'GET', path: '/orders', headers: { Authorization: 'Bearer forged' } });
  await send('GET /orders with x-request-id', { method: 'GET', path: '/orders', headers: { 'x-request-id': 'abc-1' } });
  failuresLeft = 1;
  // GET is safe to repeat, so one 503 is retried and the caller sees 200.
  await send('GET /orders, app fails once', { method: 'GET', path: '/orders' });
  failuresLeft = 1;
  // POST is not retried: the app may already have acted.
  await send('POST /orders, app fails once', { method: 'POST', path: '/orders' });
  await send('GET /crash', { method: 'GET', path: '/crash' });
  sidecar.reconfigure(new SidecarConfig({ authToken: 'rotated', retryIdempotent: false }));
  await send('after reconfigure, GET /orders', { method: 'GET', path: '/orders' });
  console.log(`metrics() -> ${JSON.stringify(sidecar.metrics())}`);
  console.log('log() ->');
  for (const line of sidecar.log()) console.log(`  ${line}`);
  try {
    new Sidecar('not a function');
  } catch (err) {
    console.log(`new Sidecar('not a function') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
