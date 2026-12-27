/**
 * The HTTP front of the BFF process, on node:http with no framework. One
 * process hosts the two BFFs and the generic gateway side by side so the
 * lesson can compare them; in production each BFF is its own deployment,
 * owned by its client team, with its own /metrics.
 *
 *   GET  /health
 *   GET  /metrics                         Prometheus text: every BFF and its downstream clients
 *   GET  /mobile/v2/home?cursor=          mobile home (cursor pagination, ETag / 304)
 *   GET  /mobile/v2/products/:id
 *   GET  /mobile/v1/home?page=            legacy shape for old app builds
 *   GET  /mobile/v1/products/:id
 *   GET  /web/products?page=&pageSize=
 *   GET  /web/products/:id
 *   POST /web/products/:id/reviews        {stars, text} + Idempotency-Key; answers X-Consistency-Token
 *   GET  /gateway/products?page=          one-size-fits-all gateway
 *   GET  /gateway/products/:id
 *   *    /svc/<service>/...               the fake downstreams, when mounted here
 *
 * Every screen honours X-Consistency-Token (the token of the review POST).
 * Every response carries X-Request-Id (the caller's when well formed); the
 * BFF sends it along with every downstream call it starts for this screen,
 * so one id finds the screen and those calls in the logs. (An answer from the
 * shared cache or from a coalesced call was fetched under the id of the
 * screen that asked first.) A partial screen also carries X-Partial.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import http from 'node:http';
import { BffError } from './errors.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { runScreen } from './observability.js';
import { parseConsistencyTokens } from './web-bff.js';

/** Latency buckets of the HTTP layer, in seconds. */
export const HTTP_BUCKETS = [0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5];

const USER = /^[A-Za-z0-9._-]{1,64}$/;
const PRODUCT = /^p\d{4}$/;

/**
 * Route label: a fixed set, never a product id.
 * @param {string} pathname
 * @returns {string}
 */
export function routeOf(pathname) {
  const p = pathname.split('/').filter(Boolean);
  if (pathname === '/health') return 'health';
  if (pathname === '/metrics') return 'metrics';
  if (p[0] === 'svc') return 'svc';
  if (p[0] === 'mobile' && (p[1] === 'v1' || p[1] === 'v2')) {
    if (p.length === 3 && p[2] === 'home') return `mobile_${p[1]}_home`;
    if (p.length === 4 && p[2] === 'products') return `mobile_${p[1]}_product`;
  }
  if (p[0] === 'web' && p[1] === 'products') {
    if (p.length === 2) return 'web_products';
    if (p.length === 3) return 'web_product';
    if (p.length === 4 && p[3] === 'reviews') return 'web_review';
  }
  if (p[0] === 'gateway' && p[1] === 'products') {
    if (p.length === 2) return 'gateway_products';
    if (p.length === 3) return 'gateway_product';
  }
  return 'other';
}

function sendJson(res, status, value, headers = {}) {
  const body = typeof value === 'string' ? value : JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...headers });
  res.end(body);
}

function intParam(params, name, fallback) {
  const raw = params.get(name);
  if (raw === null) return fallback;
  if (!/^\d{1,6}$/.test(raw)) throw new BffError(400, `"${name}" must be a positive integer`);
  return Number(raw);
}

/** The request target as a URL; "//" and the like are the client's mistake, not ours. */
function parseTarget(target) {
  try {
    return new URL(target, 'http://placeholder');
  } catch {
    throw new BffError(400, 'invalid request target');
  }
}

async function readJson(req) {
  if (!(req.headers['content-type'] ?? '').startsWith('application/json')) throw new BffError(415, 'Content-Type must be application/json');
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size > 16 * 1024) throw new BffError(413, 'request body too large');
    chunks.push(c);
  }
  try {
    const v = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (v === null || typeof v !== 'object' || Array.isArray(v)) throw new Error('not an object');
    return v;
  } catch {
    throw new BffError(400, 'body must be a JSON object');
  }
}

/** A weak ETag over the response text (mobile saves the bytes on a 304). */
export const etagOf = (text) => `W/"${createHash('sha256').update(text).digest('base64url').slice(0, 22)}"`;

/**
 * Builds the request handler.
 * @param {object} o
 * @param {{mobile: object, web: object, gateway: object}} o.bffs
 * @param {Registry} o.registry the BFF registry (bffMetrics already on it)
 * @param {object} o.metrics from bffMetrics(registry)
 * @param {Record<string, {handle: Function}>} [o.downstreams] mounted under /svc/<name>/
 * @param {object} [o.logger]
 * @param {() => object} [o.health] extra fields for /health
 */
export function createHandler({ bffs, registry, metrics, downstreams = {}, logger = silentLogger, health = () => ({}) }) {
  const hm = {
    requests: registry.counter('http_requests_total', 'HTTP requests by route and status.'),
    latency: registry.histogram('http_request_duration_seconds', 'Wall time to answer, by route.', { buckets: HTTP_BUCKETS }),
  };

  async function screen(res, log, requestId, { bff, method, query, route, minVersions, etag = false, ifNoneMatch }) {
    const r = await runScreen({ bff, method, query, metrics, screen: route, req: { requestId, minVersions, log } });
    const headers = {};
    if (r.partial.length > 0) headers['X-Partial'] = r.partial.join(',');
    if (typeof r.body?.consistencyToken === 'string') headers['X-Consistency-Token'] = r.body.consistencyToken;
    if (etag && r.status === 200) {
      headers.ETag = etagOf(r.text);
      headers['Cache-Control'] = 'private, no-cache';
      if (ifNoneMatch === headers.ETag) {
        res.writeHead(304, headers);
        res.end();
        return { status: 304, partial: r.partial };
      }
    }
    sendJson(res, r.status, r.text, headers);
    return { status: r.status, partial: r.partial };
  }

  async function route(req, res, url, log, requestId) {
    const p = url.pathname.split('/').filter(Boolean);
    const method = req.method;
    const user = req.headers['x-user-id'] ?? 'anonymous';
    if (typeof user !== 'string' || !USER.test(user)) throw new BffError(400, 'invalid X-User-Id');
    const productOf = (i) => {
      if (!PRODUCT.test(p[i])) throw new BffError(404, 'product not found');
      return p[i];
    };
    const get = () => {
      if (method !== 'GET') throw new BffError(405, 'use GET');
    };
    const name = routeOf(url.pathname);
    const inm = req.headers['if-none-match'];
    const minVersions = parseConsistencyTokens(req.headers['x-consistency-token']);
    switch (name) {
      case 'mobile_v2_home':
        get();
        return screen(res, log, requestId, { bff: bffs.mobile, method: 'home', route: name, query: { userId: user, cursor: url.searchParams.get('cursor') }, minVersions, etag: true, ifNoneMatch: inm });
      case 'mobile_v2_product':
        get();
        return screen(res, log, requestId, { bff: bffs.mobile, method: 'product', route: name, query: { id: productOf(3), userId: user }, minVersions, etag: true, ifNoneMatch: inm });
      case 'mobile_v1_home':
        get();
        return screen(res, log, requestId, { bff: bffs.mobile, method: 'homeV1', route: name, query: { page: intParam(url.searchParams, 'page', 1) }, minVersions });
      case 'mobile_v1_product':
        get();
        return screen(res, log, requestId, { bff: bffs.mobile, method: 'productV1', route: name, query: { id: productOf(3) }, minVersions });
      case 'web_products':
        get();
        return screen(res, log, requestId, { bff: bffs.web, method: 'products', route: name, query: { userId: user, page: intParam(url.searchParams, 'page', 1), pageSize: intParam(url.searchParams, 'pageSize', bffs.web.config.pageSize) }, minVersions });
      case 'web_product':
        get();
        return screen(res, log, requestId, { bff: bffs.web, method: 'product', route: name, query: { id: productOf(2), userId: user }, minVersions });
      case 'web_review': {
        if (method !== 'POST') throw new BffError(405, 'use POST');
        const body = await readJson(req);
        return screen(res, log, requestId, { bff: bffs.web, method: 'addReview', route: name, query: { id: productOf(2), userId: user, stars: body.stars, text: body.text, idempotencyKey: req.headers['idempotency-key'] } });
      }
      case 'gateway_products':
        get();
        return screen(res, log, requestId, { bff: bffs.gateway, method: 'products', route: name, query: { userId: user, page: intParam(url.searchParams, 'page', 1) } });
      case 'gateway_product':
        get();
        return screen(res, log, requestId, { bff: bffs.gateway, method: 'product', route: name, query: { id: productOf(2), userId: user } });
      default:
        throw new BffError(404, 'not found');
    }
  }

  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers['x-request-id']);
    res.setHeader('X-Request-Id', requestId);
    const log = logger.child({ requestId });
    let url;
    let name = 'other';
    let partial = [];
    try {
      url = parseTarget(req.url);
      name = routeOf(url.pathname);
      if ((name === 'health' || name === 'metrics') && req.method !== 'GET') throw new BffError(405, 'use GET');
      if (name === 'health') sendJson(res, 200, { status: 'ok', ...health() });
      else if (name === 'metrics') {
        const body = registry.render();
        res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
        res.end(body);
      } else if (name === 'svc') {
        const [, service, ...rest] = url.pathname.split('/').filter(Boolean);
        const d = Object.hasOwn(downstreams, service) ? downstreams[service] : null;
        if (!d) throw new BffError(404, 'unknown service');
        await d.handle(req, res, `/${rest.join('/')}${url.search}`);
      } else {
        const r = await route(req, res, url, log, requestId);
        partial = r.partial;
      }
    } catch (err) {
      if (!res.headersSent) {
        if (err instanceof BffError) sendJson(res, err.status, { error: err.message });
        else {
          log.error('unhandled error', { error: String(err?.stack ?? err) });
          sendJson(res, 500, { error: 'internal error' });
        }
      } else res.end();
    }
    const seconds = (performance.now() - started) / 1000;
    const status = String(res.statusCode);
    hm.requests.inc({ route: name, status });
    hm.latency.observe({ route: name }, seconds);
    if (name !== 'svc' && name !== 'metrics') {
      log.info('request', { method: req.method, route: name, status: res.statusCode, ms: Math.round(seconds * 1e5) / 100, ...(partial.length > 0 ? { partial } : {}) });
    }
  };
}

/** @returns {http.Server} */
export function createServer(options) {
  const server = http.createServer(createHandler(options));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  return server;
}

/**
 * Stops a server and every socket it holds (keep-alive ones included).
 * @param {http.Server} server
 * @returns {Promise<void>}
 */
export function stopServer(server) {
  return new Promise((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections();
  });
}
