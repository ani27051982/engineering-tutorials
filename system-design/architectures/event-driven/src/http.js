/**
 * The HTTP API on node:http, no framework:
 *
 *   POST /orders                    place an order (write side); 201 with the order id,
 *                                   the correlation id and X-Order-Version: 1; with an
 *                                   Idempotency-Key a repeat gets the first answer again
 *   GET  /orders/{id}               the order view (read model, eventually consistent);
 *                                   with X-Min-Version (or ?minVersion=) it reads your own write:
 *                                   waits briefly for the view, then falls back to the write model
 *   GET  /flows/{correlationId}     the flow rebuilt from the log lines of every service
 *   GET  /analytics                 the analytics projection
 *   GET  /health, GET /metrics
 *   POST /admin/...                 fault injection and replay (X-Admin-Token)
 * @module http
 *
 * @author Animesh Kumar Dubey
 */

import { idFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { ValidationError } from './services.js';
import { reconstructFlow } from './tracing.js';

const ORDER_ID = /^ord-[0-9a-z]{6,12}$/;
const FLOW_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/** Fixed route labels for metrics (never an id). */
export function routeOf(method, path) {
  if (path === '/orders') return method === 'POST' ? 'orders_post' : 'other';
  if (path.startsWith('/orders/')) return 'orders_get';
  if (path.startsWith('/flows/')) return 'flows';
  if (path === '/analytics') return 'analytics';
  if (path === '/health') return 'health';
  if (path === '/metrics') return 'metrics';
  if (path.startsWith('/admin/')) return 'admin';
  return 'other';
}

async function readJson(req, limit = 16 * 1024) {
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size > limit) throw Object.assign(new Error('body too large'), { status: 413 });
    chunks.push(c);
  }
  const raw = Buffer.concat(chunks).toString('utf8');
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch {
    throw Object.assign(new Error('body must be JSON'), { status: 400 });
  }
}

function json(res, status, value, headers = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(body), 'cache-control': 'no-store', ...headers });
  res.end(body);
}

/** @throws {Error} status 400 for a request target that is not a URL */
function parseTarget(target) {
  try {
    return new URL(target, 'http://local');
  } catch {
    throw Object.assign(new Error('bad request target'), { status: 400 });
  }
}

/** Percent-decodes a path segment, or null when the escapes are broken. */
function decode(segment) {
  try {
    return decodeURIComponent(segment);
  } catch {
    return null;
  }
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * @param {object} o
 * @param {ReturnType<import('./system.js').createSystem>} o.sys
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<import('./observability.js').createMetrics>} o.metrics
 * @param {import('./log.js').LogStore} o.logStore
 * @param {object} [o.logger] request logs
 * @param {string} [o.adminToken]
 * @param {number} [o.ryowWaitMs] how long GET waits for the view before falling back
 * @returns {(req: import('node:http').IncomingMessage, res: import('node:http').ServerResponse) => Promise<void>}
 */
export function createHandler({ sys, registry, metrics, logStore, logger = silentLogger, adminToken = 'dev-admin-token', ryowWaitMs = 200 }) {
  const view = sys.view;
  const order = sys.services.order;

  const routes = {
    async orders_post(req, res) {
      const body = await readJson(req);
      const header = req.headers['x-correlation-id'];
      const correlationId = header === undefined ? undefined : idFrom(header);
      try {
        const { order: o, correlationId: cid, replayed } = sys.place(body, { correlationId, idempotencyKey: req.headers['idempotency-key'] });
        // An order never changes in the write model, so a repeat gets the same bytes as the first request.
        const out = { orderId: o.orderId, correlationId: cid, status: 'PLACED', version: 1, total: o.total, currency: o.currency, links: { self: `/orders/${o.orderId}`, flow: `/flows/${cid}` } };
        json(res, 201, out, { location: `/orders/${o.orderId}`, 'x-correlation-id': cid, 'x-order-version': '1', ...(replayed ? { 'idempotent-replayed': 'true' } : {}) });
        return { status: 201, correlationId: cid, replayed };
      } catch (err) {
        if (err instanceof ValidationError) {
          json(res, 400, { error: 'invalid order', problems: err.problems });
          return { status: 400 };
        }
        throw err;
      }
    },

    async orders_get(req, res, url) {
      const id = url.pathname.slice('/orders/'.length);
      if (!ORDER_ID.test(id)) {
        json(res, 400, { error: 'order id must look like ord-000001' });
        return { status: 400 };
      }
      const rawMin = req.headers['x-min-version'] ?? url.searchParams.get('minVersion');
      const min = rawMin === null || rawMin === undefined ? 0 : Number(rawMin);
      if (!Number.isInteger(min) || min < 0 || min > 6) {
        json(res, 400, { error: 'X-Min-Version must be an integer from 0 to 6' });
        return { status: 400 };
      }
      let o = view.get(id);
      if (min === 0) {
        if (!o) {
          json(res, 404, { error: 'order not found in the read model (it may be behind: send X-Min-Version to read your own write)' });
          return { status: 404 };
        }
        json(res, 200, o, { 'x-read-source': 'read-model', 'x-order-version': String(o.version) });
        return { status: 200 };
      }
      // Read your own write: wait a little for the projection, then fall back to the source of truth.
      let source = 'read_model';
      if (!o || o.version < min) {
        source = 'waited';
        const until = performance.now() + ryowWaitMs;
        while ((!o || o.version < min) && performance.now() < until) {
          await sleep(2);
          o = view.get(id);
        }
      }
      if (o && o.version >= min) {
        metrics.ryow.inc({ source });
        json(res, 200, o, { 'x-read-source': source === 'waited' ? 'read-model-after-wait' : 'read-model', 'x-order-version': String(o.version) });
        return { status: 200 };
      }
      const w = order.orders.get(id);
      if (w && min <= 1) {
        metrics.ryow.inc({ source: 'write_model' });
        const answer = { orderId: w.orderId, status: 'PLACED', version: 1, customerId: w.customerId, restaurantId: w.restaurantId, city: w.city, items: w.items, total: w.total, currency: w.currency, courierId: null, history: [] };
        json(res, 200, answer, { 'x-read-source': 'write-model', 'x-order-version': '1' });
        return { status: 200 };
      }
      if (!w) {
        json(res, 404, { error: 'unknown order' });
        return { status: 404 };
      }
      json(res, 503, { error: `the read model has not reached version ${min} yet`, version: o?.version ?? 0 }, { 'retry-after': '1' });
      return { status: 503 };
    },

    async flows(_req, res, url) {
      const cid = decode(url.pathname.slice('/flows/'.length));
      if (cid === null || !FLOW_ID.test(cid)) {
        json(res, 400, { error: 'bad correlation id' });
        return { status: 400 };
      }
      const flow = reconstructFlow(logStore.find(cid), cid);
      if (!flow) {
        json(res, 404, { error: 'no log lines for this correlation id' });
        return { status: 404 };
      }
      json(res, 200, flow);
      return { status: 200 };
    },

    async analytics(_req, res) {
      json(res, 200, sys.analytics.snapshot());
      return { status: 200 };
    },

    async health(_req, res) {
      const groups = Object.fromEntries(Object.entries(sys.groups).map(([n, g]) => [n, { members: g.members.size, lag: g.lag() }]));
      json(res, 200, { status: 'ok', style: sys.style, flow: sys.flow, partitions: sys.bus.partitionCount('orders'), orders: view.orders.size, dlq: sys.dlqCount(), groups });
      return { status: 200 };
    },

    async metrics(_req, res) {
      const text = registry.render();
      res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
      res.end(text);
      return { status: 200 };
    },

    async admin(req, res, url) {
      if (req.method !== 'POST') {
        json(res, 405, { error: 'POST only' });
        return { status: 405 };
      }
      if (!adminToken || req.headers['x-admin-token'] !== adminToken) { // an empty token would let an empty header in
        json(res, 401, { error: 'X-Admin-Token required' });
        return { status: 401 };
      }
      const body = await readJson(req);
      const parts = url.pathname.split('/').filter(Boolean); // admin, ...
      if (parts[1] === 'consumers' && parts.length === 4 && Object.hasOwn(sys.consumers, parts[2]) && (parts[3] === 'pause' || parts[3] === 'resume')) {
        for (const c of sys.consumers[parts[2]]) c[parts[3]]();
        json(res, 200, { group: parts[2], paused: parts[3] === 'pause', lag: sys.lag(parts[2]) });
        return { status: 200 };
      }
      if (parts[1] === 'order-api' && parts.length === 2) {
        if (typeof body?.down !== 'boolean') {
          json(res, 400, { error: 'body {"down": true|false}' });
          return { status: 400 };
        }
        order.readApiDown = body.down;
        json(res, 200, { readApiDown: order.readApiDown });
        return { status: 200 };
      }
      if (parts[1] === 'replay' && parts.length === 2) {
        const t0 = performance.now();
        const r = sys.rebuildAnalytics();
        json(res, 200, { events: r.events, matchesLive: r.matchesLive, ms: Math.round((performance.now() - t0) * 100) / 100 });
        return { status: 200 };
      }
      json(res, 404, { error: 'unknown admin endpoint' });
      return { status: 404 };
    },
  };

  return async (req, res) => {
    const started = performance.now();
    let route = 'other';
    let out = { status: 500 };
    try {
      // Inside the try: `GET //` is no valid URL, and an error thrown outside would end the process.
      const url = parseTarget(req.url);
      route = routeOf(req.method, url.pathname);
      const fn = routes[route];
      if (!fn || (route !== 'orders_post' && route !== 'admin' && req.method !== 'GET')) {
        out = { status: 404 };
        json(res, 404, { error: 'not found' });
      } else out = await fn(req, res, url);
    } catch (err) {
      out = { status: err.status ?? 500 };
      if (!res.headersSent) json(res, out.status, { error: out.status === 500 ? 'internal error' : err.message });
      else res.destroy();
      if (out.status === 500) logger.error('request failed', { route, error: err.message });
    } finally {
      const s = (performance.now() - started) / 1000;
      metrics.http.inc({ route, status: String(out.status) });
      metrics.httpLatency.observe({ route }, s);
      if (route === 'orders_post' || route === 'orders_get' || route === 'flows') {
        logger.info('request', { method: req.method, route, status: out.status, ms: Math.round(s * 100_000) / 100, ...(out.correlationId ? { correlationId: out.correlationId } : {}), ...(out.replayed ? { replayed: true } : {}) });
      }
    }
  };
}
