/**
 * API Gateway pattern: one entry point that routes each request to the
 * right backend service and adds cross-cutting concerns (here: a request id).
 *
 * Routing rule (matches `fixtures/regression/apigateway.json`): the longest
 * route prefix that matches on a *path-segment boundary* wins.
 * "/users" matches "/users" and "/users/42" but not "/usersx".
 * The route "/" is a catch-all. No match means 404.
 *
 * The gateway itself is transport-agnostic (plain request objects in, plain
 * response objects out), which keeps it unit-testable. {@link createHttpServer}
 * puts it behind Node's real `http` server.
 *
 * @module microservices/apigateway/api-gateway
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';

/** Header the gateway adds to every forwarded request and every response. */
export const REQUEST_ID_HEADER = 'x-request-id';

/**
 * @typedef {object} GatewayRequest
 * @property {string} [method] defaults to "GET"
 * @property {string} path may include a query string, which routing ignores
 * @property {Record<string, string>} [headers] lower-case names
 * @property {string} [body]
 */

/**
 * @typedef {object} GatewayResponse
 * @property {number} status HTTP status code
 * @property {Record<string, string>} headers lower-case names
 * @property {string} body
 */

/**
 * @callback ServiceHandler
 * @param {GatewayRequest & {headers: Record<string, string>}} request forwarded request
 * @returns {GatewayResponse | Promise<GatewayResponse>}
 */

/**
 * Ordered collection of (prefix, service) routes with longest-prefix matching.
 */
export class RouteTable {
  /** @type {Array<{prefix: string, service: string}>} */
  #routes = [];

  /**
   * Adds a route.
   * @param {string} prefix "/" or "/a/b" (leading slash, no trailing slash)
   * @param {string} service backend service name
   * @throws {TypeError} for a malformed prefix
   * @throws {Error} when the prefix is already routed
   */
  add(prefix, service) {
    if (typeof prefix !== 'string' || !prefix.startsWith('/') || (prefix.length > 1 && prefix.endsWith('/'))) {
      throw new TypeError(`route prefix must start with "/" and not end with "/": ${prefix}`);
    }
    if (this.#routes.some((r) => r.prefix === prefix)) {
      throw new Error(`duplicate route: ${prefix}`);
    }
    this.#routes.push({ prefix, service });
  }

  /**
   * Finds the service for a path. O(number of routes).
   * @param {string} path request path (query string ignored)
   * @returns {string | null} service name, or null when nothing matches
   */
  match(path) {
    const cleanPath = stripQuery(path);
    let best = null;
    let bestLength = -1;
    for (const { prefix, service } of this.#routes) {
      if (prefixMatches(prefix, cleanPath) && prefix.length > bestLength) {
        best = service;
        bestLength = prefix.length;
      }
    }
    return best;
  }
}

/**
 * Segment-boundary prefix test. Plain `startsWith` would wrongly route
 * "/usersx" to "/users"; requiring the next character to be "/" fixes that.
 * @param {string} prefix
 * @param {string} path
 * @returns {boolean}
 */
export function prefixMatches(prefix, path) {
  return prefix === '/' || path === prefix || path.startsWith(`${prefix}/`);
}

/**
 * @param {string} path
 * @returns {string}
 */
function stripQuery(path) {
  const q = path.indexOf('?');
  return q === -1 ? path : path.slice(0, q);
}

/**
 * Returns a deterministic request-id generator: "req-1", "req-2", ...
 * @returns {() => string}
 */
export function sequentialIds() {
  let n = 0;
  return () => `req-${++n}`;
}

/** The gateway. */
export class ApiGateway {
  /** @type {RouteTable} */
  routes = new RouteTable();
  /** @type {Map<string, ServiceHandler>} */
  #handlers = new Map();
  #nextId;

  /** @param {{idGenerator?: () => string}} [options] injected so tests get stable ids */
  constructor({ idGenerator = sequentialIds() } = {}) {
    this.#nextId = idGenerator;
  }

  /**
   * Routes `prefix` to `service`.
   * @param {string} prefix
   * @param {string} service
   * @returns {this}
   */
  route(prefix, service) {
    this.routes.add(prefix, service);
    return this;
  }

  /**
   * Registers the handler that implements a service.
   * @param {string} service
   * @param {ServiceHandler} handler
   * @returns {this}
   */
  register(service, handler) {
    if (typeof handler !== 'function') {
      throw new TypeError('handler must be a function');
    }
    this.#handlers.set(service, handler);
    return this;
  }

  /**
   * Routes one request.
   *
   * - no matching route -> 404
   * - route but no registered handler -> 502 (misconfiguration)
   * - handler throws -> `error.statusCode` (or, for a wrapper such as
   *   `RetryExhaustedError`, `error.cause.statusCode`) if it is a 4xx/5xx
   *   status (the circuit breaker uses 503), otherwise 502 Bad Gateway
   *
   * Every response carries the request id; an incoming id is kept so a trace
   * can follow one request across services.
   *
   * @param {GatewayRequest} request
   * @returns {Promise<GatewayResponse>}
   */
  async handle(request) {
    const headers = { ...(request.headers ?? {}) };
    const requestId = headers[REQUEST_ID_HEADER] || this.#nextId();
    headers[REQUEST_ID_HEADER] = requestId;

    const service = this.routes.match(request.path);
    if (service === null) {
      return respond(404, requestId, `no route for ${stripQuery(request.path)}`);
    }
    const handler = this.#handlers.get(service);
    if (!handler) {
      return respond(502, requestId, `no handler registered for ${service}`);
    }
    try {
      const response = await handler({ ...request, method: request.method ?? 'GET', headers });
      const own = Object.entries(response.headers ?? {}).filter(([name]) => name.toLowerCase() !== REQUEST_ID_HEADER);
      return {
        status: response.status,
        headers: { ...Object.fromEntries(own), [REQUEST_ID_HEADER]: requestId },
        body: response.body ?? '',
      };
    } catch (err) {
      // Not err.message: it can name hosts, tables or queries. That belongs in
      // the service's own log, not in an answer to the outside.
      return respond(statusFor(err), requestId, `service ${service} unavailable`);
    }
  }
}

/**
 * Maps a handler error to an HTTP status: the error's own `statusCode`, then
 * its `cause`'s, then 502.
 * @param {any} err
 * @returns {number}
 */
export function statusFor(err) {
  for (const candidate of [err?.statusCode, err?.cause?.statusCode]) {
    if (Number.isInteger(candidate) && candidate >= 400 && candidate <= 599) {
      return candidate;
    }
  }
  return 502;
}

/**
 * @param {number} status
 * @param {string} requestId
 * @param {string} body
 * @returns {GatewayResponse}
 */
function respond(status, requestId, body) {
  return { status, headers: { [REQUEST_ID_HEADER]: requestId, 'content-type': 'text/plain' }, body };
}

/**
 * Wraps a gateway in a real Node HTTP server. Call `.listen(0, '127.0.0.1')`
 * on the result to get a free port (tests do exactly that).
 * @param {ApiGateway} gateway
 * @returns {http.Server}
 */
export function createHttpServer(gateway) {
  return http.createServer(async (req, res) => {
    // createServer ignores the promise of an async listener. An error that
    // escaped here would be an unhandled rejection, which ends the process.
    try {
      await forward(gateway, req, res);
    } catch {
      // Usually the client hung up in the middle of its body.
      if (!res.headersSent) res.writeHead(502);
      res.end();
    }
  });
}

async function forward(gateway, req, res) {
  const chunks = [];
  for await (const chunk of req) {
    chunks.push(chunk);
  }
  const headers = {};
  for (const [name, value] of Object.entries(req.headers)) {
    headers[name] = Array.isArray(value) ? value.join(', ') : String(value);
  }
  const response = await gateway.handle({
    method: req.method,
    path: req.url ?? '/',
    headers,
    body: Buffer.concat(chunks).toString('utf8'),
  });
  try {
    res.writeHead(response.status, response.headers);
  } catch {
    // The service returned a status or a header that HTTP does not allow.
    res.writeHead(502, { [REQUEST_ID_HEADER]: response.headers[REQUEST_ID_HEADER] });
    res.end('bad gateway');
    return;
  }
  res.end(response.body);
}

/**
 * Runnable demo: one gateway routes requests to two in-process services by
 * longest path prefix, stamps every request and response with an
 * `x-request-id` (or keeps the caller's), and turns failures into statuses:
 * 404 with no route, 502 with no handler or a plain error, and the error's
 * own `statusCode` when it has one. Everything runs through
 * `gateway.handle()`; no HTTP server is started (see `createHttpServer` and
 * the integration test for the real-HTTP version).
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/apigateway/api-gateway.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== API Gateway: routing, request ids, error mapping ==');
  const gateway = new ApiGateway()
    .route('/users', 'user-service')
    .route('/users/admin', 'admin-service')
    .route('/orders', 'order-service')
    .route('/billing', 'billing-service')
    .register('user-service', (req) => ({ status: 200, body: `user-service saw ${req.method} ${req.path}` }))
    .register('admin-service', () => ({ status: 200, body: 'admin-service' }))
    .register('order-service', async (req) => {
      if (req.path.endsWith('/broken')) throw new Error('database timeout');
      const err = new Error('breaker open');
      err.statusCode = 503;
      throw err;
    });
  // billing-service has a route but no handler, on purpose.
  const requests = [
    { path: '/users/42?verbose=1' },
    { path: '/users/admin/audit' },
    { path: '/usersx' },
    { method: 'POST', path: '/users', headers: { 'x-request-id': 'client-abc' } },
    { path: '/orders/7' },
    { path: '/orders/broken' },
    { path: '/billing/1' },
  ];
  for (const request of requests) {
    const res = await gateway.handle(request);
    console.log(
      `${request.method ?? 'GET'} ${request.path} -> ${res.status} [${res.headers['x-request-id']}] ${res.body}`,
    );
  }
  try {
    gateway.route('/orders', 'other');
  } catch (err) {
    console.log(`route('/orders') again -> error: ${err.name}: ${err.message}`);
  }
  try {
    gateway.route('users/', 'x');
  } catch (err) {
    console.log(`route('users/') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
