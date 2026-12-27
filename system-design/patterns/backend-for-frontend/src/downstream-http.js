/**
 * Serves one fake downstream service over HTTP, with its own /health and
 * /metrics, so the BFF talks to it exactly as it would to a real service
 * (keep-alive sockets, status codes, JSON). Tests start each one on
 * 127.0.0.1 port 0; `make run` mounts all four under /svc/<name>/ on the
 * BFF's own port, so the demo needs a single port.
 *
 * Chaos for demos and tests: POST /_chaos {delayMs, failRate, failNext}
 * makes every later call wait delayMs, fail with 503 at the given rate, or
 * fail the next N calls. POST /_chaos {} clears it.
 *
 * Metrics (the service's side of the story):
 *   downstream_requests_total{service,op,status}
 *   downstream_request_duration_seconds{service,op}
 *   downstream_batch_keys{service,op}   keys per batch call (histogram)
 *   downstream_inflight{service}
 * @module downstream-http
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { ServiceError } from './errors.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { LATENCY_BUCKETS } from './observability.js';
import { OPS } from './services.js';

const BATCH_BUCKETS = [1, 2, 4, 8, 16, 32, 64, 100];
const MAX_BODY = 16 * 1024;

function send(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

async function readJson(req) {
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size > MAX_BODY) throw new ServiceError(413, 'body too large');
    chunks.push(c);
  }
  try {
    const v = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
    if (v === null || typeof v !== 'object' || Array.isArray(v)) throw new Error('not an object');
    return v;
  } catch {
    throw new ServiceError(400, 'body must be a JSON object');
  }
}

/** Query string -> typed arguments for a GET operation. */
export function decodeQuery(spec, params) {
  const args = {};
  for (const [name, type] of Object.entries(spec.params)) {
    const raw = params.get(name);
    if (raw === null) continue;
    const kind = type.replace('?', '');
    if (kind === 'int') args[name] = /^\d{1,9}$/.test(raw) ? Number(raw) : raw;
    else if (kind === 'ids') args[name] = raw.split(',').filter(Boolean);
    else args[name] = raw;
  }
  return args;
}

/**
 * Builds the request handler of one downstream.
 * @param {{name: string, handle: Function}} service
 * @param {{registry?: Registry, rand?: () => number}} [options]
 * @returns {{handle: (req, res, path: string) => Promise<void>, registry: Registry, chaos: object}}
 */
export function createDownstreamHandler(service, { registry = new Registry(), rand = Math.random } = {}) {
  const name = service.name;
  const ops = OPS[name];
  const m = {
    requests: registry.counter('downstream_requests_total', 'Requests served by the downstream, by service, op and status.'),
    latency: registry.histogram('downstream_request_duration_seconds', 'Time to answer, by service and op.', { buckets: LATENCY_BUCKETS }),
    batch: registry.histogram('downstream_batch_keys', 'Keys per batch request, by service and op.', { buckets: BATCH_BUCKETS }),
    inflight: registry.gauge('downstream_inflight', 'Requests being served now.'),
  };
  m.inflight.set({ service: name }, 0);
  const chaos = { delayMs: 0, failRate: 0, failNext: 0 };

  const handle = async (req, res, path) => {
    let url;
    try {
      url = new URL(path, 'http://placeholder');
    } catch {
      return send(res, 400, { error: 'invalid request target' }); // "GET //" for example
    }
    if (url.pathname === '/health') return send(res, 200, { status: 'ok', service: name });
    if (url.pathname === '/metrics') {
      const body = registry.render();
      res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
      return res.end(body);
    }
    if (url.pathname === '/_chaos' && req.method === 'POST') {
      try {
        const b = await readJson(req);
        chaos.delayMs = Number.isFinite(b.delayMs) ? Math.max(0, Math.min(b.delayMs, 30_000)) : 0;
        chaos.failRate = Number.isFinite(b.failRate) ? Math.max(0, Math.min(b.failRate, 1)) : 0;
        chaos.failNext = Number.isInteger(b.failNext) ? Math.max(0, b.failNext) : 0;
        return send(res, 200, { service: name, chaos });
      } catch (err) {
        return send(res, err.status ?? 400, { error: err.message });
      }
    }
    const entry = Object.entries(ops).find(([, s]) => s.path === url.pathname && s.method === req.method);
    if (!entry) return send(res, 404, { error: 'not found' });
    const [op, spec] = entry;
    const started = performance.now();
    m.inflight.inc({ service: name });
    let status = 200;
    try {
      const args = spec.method === 'POST' ? await readJson(req) : decodeQuery(spec, url.searchParams);
      if (chaos.delayMs > 0) await new Promise((r) => setTimeout(r, chaos.delayMs));
      if (chaos.failNext > 0 || (chaos.failRate > 0 && rand() < chaos.failRate)) {
        if (chaos.failNext > 0) chaos.failNext--;
        throw new ServiceError(503, 'injected failure');
      }
      if (spec.batch && Array.isArray(args[spec.batch])) m.batch.observe({ service: name, op }, args[spec.batch].length);
      const result = service.handle(op, args);
      send(res, 200, result);
    } catch (err) {
      status = err instanceof ServiceError ? err.status : 500;
      if (!res.headersSent) send(res, status, { error: err instanceof ServiceError ? err.message : 'internal error' });
    } finally {
      m.inflight.inc({ service: name }, -1);
      m.requests.inc({ service: name, op, status: String(status) });
      m.latency.observe({ service: name, op }, (performance.now() - started) / 1000);
    }
    return undefined;
  };
  return { handle, registry, chaos };
}

/**
 * A standalone server for one downstream (tests bind it on port 0).
 * @param {{name: string, handle: Function}} service
 * @param {object} [options] see createDownstreamHandler
 * @returns {http.Server & {downstream: ReturnType<typeof createDownstreamHandler>, connections: number}}
 */
export function createDownstreamServer(service, options) {
  const d = createDownstreamHandler(service, options);
  const server = http.createServer((req, res) => d.handle(req, res, req.url));
  server.downstream = d;
  server.connections = 0;
  server.on('connection', () => server.connections++);
  return server;
}
