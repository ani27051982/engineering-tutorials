/**
 * The HTTP front door on node:http, no framework. Two parts:
 *
 * The API gateway (routes to functions):
 *   GET  /api/products/{id}        get-product, synchronous
 *   POST /api/orders               create-order, synchronous (queues the payment)
 *   POST /api/reports              report, asynchronous: 202 with the request id
 *   POST /api/checkout             starts the checkout workflow: 202 with the execution id
 *                                  (a repeated orderId: 200 with the execution there is)
 *   GET  /api/checkout/{id}        the execution: status, history, cost
 *
 * The platform API:
 *   POST /functions/{name}/invocations   X-Invocation-Type: RequestResponse (default) or Event
 *   GET  /functions, GET /functions/{name}
 *   PUT  /functions/{name}/concurrency   {reserved, provisioned}   (X-Admin-Token)
 *   PUT  /functions/{name}/fault         {errorRate, extraMs}      (X-Admin-Token)
 *   GET  /queues/payments, GET /dlq, GET /payments/{orderId}, GET /logs/{requestId}
 *   GET  /health, GET /metrics
 *
 * How an invocation maps to HTTP (the gateway's view): ok -> the handler's
 * statusCode (200 by default); throttled -> 429 with Retry-After; timeout
 * -> 504; handler error or out of memory -> 502. Every answer carries the
 * request id, and invocations carry X-Cold-Start, X-Init-Duration-Ms,
 * X-Duration-Ms and X-Billed-Duration-Ms.
 * @module http
 *
 * @author Animesh Kumar Dubey
 */

import { idFrom, isSafeId, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { ConfigError, OUTCOME } from './platform.js';

const NAME = /^[a-z][a-z0-9-]{0,63}$/;
const PRODUCT = /^[A-Za-z0-9-]{1,32}$/;

/** Fixed route labels for metrics (never an id). */
export function routeOf(method, path) {
  if (path.startsWith('/api/products/')) return 'api_products';
  if (path === '/api/orders') return 'api_orders';
  if (path === '/api/reports') return 'api_reports';
  if (path === '/api/checkout') return 'api_checkout_start';
  if (path.startsWith('/api/checkout/')) return 'api_checkout_get';
  if (/^\/functions\/[^/]+\/invocations$/.test(path)) return 'invoke';
  if (/^\/functions\/[^/]+\/(concurrency|fault)$/.test(path)) return 'admin';
  if (path === '/functions' || path.startsWith('/functions/')) return 'functions';
  if (path.startsWith('/queues/')) return 'queues';
  if (path === '/dlq') return 'dlq';
  if (path.startsWith('/payments/')) return 'payments';
  if (path.startsWith('/logs/')) return 'logs';
  if (path === '/health') return 'health';
  if (path === '/metrics') return 'metrics';
  return 'other';
}

const METHODS = {
  api_products: 'GET', api_orders: 'POST', api_reports: 'POST', api_checkout_start: 'POST', api_checkout_get: 'GET', invoke: 'POST', admin: 'PUT',
  functions: 'GET', queues: 'GET', dlq: 'GET', payments: 'GET', logs: 'GET', health: 'GET', metrics: 'GET',
};

async function readJson(req, limit = 64 * 1024) {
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

/** Maps an invocation report to the gateway's status, body and headers. */
export function gatewayAnswer(r) {
  const headers = { 'x-request-id': r.requestId };
  if (r.outcome !== OUTCOME.THROTTLED) {
    Object.assign(headers, {
      'x-cold-start': String(r.coldStart), 'x-init-duration-ms': String(r.initMs), 'x-duration-ms': String(r.durationMs),
      'x-billed-duration-ms': String(r.billedMs), 'x-instance-id': r.instanceId,
    });
  }
  switch (r.outcome) {
    case OUTCOME.OK: {
      const v = r.value;
      if (v && typeof v === 'object' && Number.isInteger(v.statusCode)) return { status: v.statusCode, body: v.body ?? null, headers };
      return { status: 200, body: v ?? null, headers };
    }
    case OUTCOME.THROTTLED:
      return { status: 429, body: { error: 'Rate exceeded: no concurrency available', reason: r.throttleReason }, headers: { ...headers, 'retry-after': '1' } };
    case OUTCOME.TIMEOUT:
      return { status: 504, body: { error: r.error }, headers };
    default:
      return { status: 502, body: { error: 'function error', errorType: r.errorType ?? r.outcome, message: r.error }, headers: { ...headers, 'x-function-error': r.errorType ?? r.outcome } };
  }
}

/**
 * @param {object} o
 * @param {ReturnType<import('./app.js').createApp>} o.app
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<import('./observability.js').createMetrics>} o.metrics
 * @param {import('./log.js').LogStore} o.logStore
 * @param {object} [o.logger] request logs
 * @param {string} [o.adminToken]
 */
export function createHandler({ app, registry, metrics, logStore, logger = silentLogger, adminToken = 'dev-admin-token' }) {
  const { platform, orchestrator, invoker } = app;
  const invoke = (name, event, opts) => new Promise((resolve) => platform.invoke(name, event, opts, resolve));
  const sync = async (res, name, event, requestId) => {
    const a = gatewayAnswer(await invoke(name, event, { requestId, source: 'gateway' }));
    json(res, a.status, a.body, a.headers);
    return a.status;
  };
  const isAdmin = (req) => Boolean(adminToken) && req.headers['x-admin-token'] === adminToken; // an empty token opens nothing

  const routes = {
    async api_products(req, res, url, rid) {
      const id = decodeURIComponent(url.pathname.slice('/api/products/'.length));
      if (!PRODUCT.test(id)) {
        json(res, 400, { error: 'bad product id' });
        return 400;
      }
      return sync(res, 'get-product', { productId: id }, rid);
    },
    async api_orders(req, res, _url, rid) {
      return sync(res, 'create-order', await readJson(req), rid);
    },
    async api_reports(req, res, _url, rid) {
      const body = await readJson(req);
      invoker.invoke('report', body, { requestId: rid });
      json(res, 202, { requestId: rid, status: 'accepted' });
      return 202;
    },
    async api_checkout_start(req, res, _url, rid) {
      const body = await readJson(req);
      // One execution per order: a client that lost the answer and asks again gets the one that is there.
      const dedupeKey = typeof body?.orderId === 'string' ? `checkout:${body.orderId}` : null;
      const known = orchestrator.byKey.get(dedupeKey);
      const ex = orchestrator.start(app.workflows.checkout, body, { executionId: `exec-${rid}`, dedupeKey });
      const replayed = ex === known;
      const status = replayed ? 200 : 202;
      json(res, status, { executionId: ex.id, status: ex.status, replayed, links: { self: `/api/checkout/${ex.id}` } }, { location: `/api/checkout/${ex.id}` });
      return status;
    },
    async api_checkout_get(_req, res, url, rid) {
      const id = decodeURIComponent(url.pathname.slice('/api/checkout/'.length));
      const ex = orchestrator.get(id);
      if (!ex) {
        json(res, 404, { error: 'no such execution' });
        return 404;
      }
      json(res, 200, orchestrator.view(ex));
      return 200;
    },
    async invoke(req, res, url, rid) {
      const name = url.pathname.split('/')[2];
      if (!NAME.test(name) || !platform.fns.has(name)) {
        json(res, 404, { error: 'no such function' });
        return 404;
      }
      const type = req.headers['x-invocation-type'] ?? 'RequestResponse';
      const event = await readJson(req);
      if (type === 'Event') {
        invoker.invoke(name, event, { requestId: rid });
        json(res, 202, { requestId: rid, status: 'accepted' });
        return 202;
      }
      if (type !== 'RequestResponse') {
        json(res, 400, { error: 'X-Invocation-Type must be RequestResponse or Event' });
        return 400;
      }
      return sync(res, name, event, rid);
    },
    async functions(_req, res, url) {
      const name = url.pathname.split('/')[2];
      if (!name) {
        json(res, 200, { account: platform.concurrency(), functions: platform.describe() });
        return 200;
      }
      if (!platform.fns.has(name)) {
        json(res, 404, { error: 'no such function' });
        return 404;
      }
      json(res, 200, { ...platform.describe().find((f) => f.name === name), stats: platform.stats(name) });
      return 200;
    },
    async admin(req, res, url) {
      if (!isAdmin(req)) {
        json(res, 401, { error: 'X-Admin-Token required' });
        return 401;
      }
      const [, , name, what] = url.pathname.split('/');
      if (!platform.fns.has(name)) {
        json(res, 404, { error: 'no such function' });
        return 404;
      }
      const body = await readJson(req);
      try {
        if (what === 'concurrency') {
          const out = platform.setConcurrency(name, { reserved: body.reserved, provisioned: body.provisioned });
          json(res, 200, { function: name, ...out });
        } else {
          const errorRate = body.errorRate ?? 0;
          const extraMs = body.extraMs ?? 0;
          if (typeof errorRate !== 'number' || errorRate < 0 || errorRate > 1 || typeof extraMs !== 'number' || extraMs < 0 || extraMs > 60_000) {
            json(res, 400, { error: 'errorRate 0..1, extraMs 0..60000' });
            return 400;
          }
          platform.setFault(name, { errorRate, extraMs });
          json(res, 200, { function: name, fault: { errorRate, extraMs } });
        }
        return 200;
      } catch (err) {
        if (err instanceof ConfigError) {
          json(res, 400, { error: err.message });
          return 400;
        }
        throw err;
      }
    },
    async queues(_req, res, url) {
      const q = app.queues[url.pathname.split('/')[2]];
      if (!q) {
        json(res, 404, { error: 'no such queue' });
        return 404;
      }
      const { perPartition, ...stats } = q.stats;
      const esm = app.pollers[q.name];
      json(res, 200, { name: q.name, partitions: q.partitions, ordered: q.ordered, depth: q.depth, oldestAgeMs: Math.round(q.oldestAgeMs()), perPartition, stats, poller: esm?.stats ?? null, dlq: q.dlq.size });
      return 200;
    },
    async dlq(_req, res) {
      const tail = (d) => ({ name: d.name, size: d.size, byReason: d.byReason, last: d.items.slice(-20) });
      json(res, 200, { async: tail(app.dlq), payments: tail(app.queues.payments.dlq) });
      return 200;
    },
    async payments(_req, res, url) {
      const orderId = decodeURIComponent(url.pathname.slice('/payments/'.length));
      const p = app.services.provider;
      json(res, 200, { orderId, charges: p.chargesFor(orderId), refunds: p.refundsFor(orderId), totals: { ...p.stats, ...p.summary() } });
      return 200;
    },
    async logs(_req, res, url) {
      const id = decodeURIComponent(url.pathname.slice('/logs/'.length));
      if (!isSafeId(id)) {
        json(res, 400, { error: 'bad request id' });
        return 400;
      }
      const lines = logStore.find(id);
      json(res, lines.length ? 200 : 404, { requestId: id, lines });
      return lines.length ? 200 : 404;
    },
    async health(_req, res) {
      const c = platform.concurrency();
      json(res, 200, {
        status: 'ok', account: { inUse: c.account, limit: c.limit }, instances: Object.fromEntries(Object.entries(c.byFunction).map(([k, v]) => [k, v.instances])),
        asyncDepth: invoker.depth, payments: { depth: app.queues.payments.depth, dlq: app.queues.payments.dlq.size }, asyncDlq: app.dlq.size, db: { open: app.db.inUse, max: app.db.maxConnections },
      });
      return 200;
    },
    async metrics(_req, res) {
      const text = registry.render();
      res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
      res.end(text);
      return 200;
    },
  };

  return async (req, res) => {
    const started = performance.now();
    const target = req.url.startsWith('/') ? `http://local${req.url}` : req.url; // '//x' is a path here, not a host
    const url = URL.canParse(target) ? new URL(target) : null;
    const route = url ? routeOf(req.method, url.pathname) : 'other';
    const rid = idFrom(req.headers['x-request-id'], () => platform.makeId());
    res.setHeader('x-request-id', rid); // on every answer, whatever route writes it
    let status = 500;
    try {
      if (!url) throw Object.assign(new Error('bad request target'), { status: 400 });
      const fn = routes[route];
      if (!fn || METHODS[route] !== req.method) {
        status = fn ? 405 : 404;
        json(res, status, { error: fn ? `${METHODS[route]} only` : 'not found' });
      } else status = await fn(req, res, url, rid);
    } catch (err) {
      status = err instanceof URIError ? 400 : err.status ?? 500; // a path such as /logs/%zz
      if (!res.headersSent) json(res, status, { error: status === 500 ? 'internal error' : err.message });
      else res.destroy();
      if (status === 500) logger.error('request failed', { requestId: rid, route, error: err.message });
    } finally {
      const s = (performance.now() - started) / 1000;
      metrics.http.inc({ route, status: String(status) });
      metrics.httpLatency.observe({ route }, s);
      if (route.startsWith('api_') || route === 'invoke' || route === 'admin') logger.info('request', { requestId: rid, method: req.method, route, status, ms: Math.round(s * 100_000) / 100 });
    }
  };
}
