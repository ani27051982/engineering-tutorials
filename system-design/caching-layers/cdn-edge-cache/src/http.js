/**
 * The real HTTP side, on node:http with no framework:
 *
 * - `httpUpstream(url)`: how a cache node calls the next tier or the
 *   origin over HTTP (keep-alive pool); connection errors become
 *   UpstreamError so the node can fall back, serve stale or answer 502.
 * - `createOriginServer(origin)`: serves the Origin object.
 * - `createFrontHandler(...)`: the front of a tier (the edge PoP on the
 *   public port, or the shield): parses the request, hands it to the cache
 *   (`Pop.handle` or `EdgeCache.handle`), writes the answer, logs one JSON
 *   line with the request id, and serves /health, /metrics and the admin
 *   API under /_cdn/.
 * @module http
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { UpstreamError } from './edge.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';

/** Hop-by-hop headers never copied between connections. */
const HOP = new Set(['connection', 'keep-alive', 'transfer-encoding', 'content-length', 'proxy-connection', 'upgrade', 'te', 'trailer']);

/** Node's IncomingHttpHeaders to a plain object of strings (lower case names). */
export function flattenHeaders(raw) {
  const out = {};
  for (const [k, v] of Object.entries(raw)) {
    if (v === undefined) continue;
    out[k.toLowerCase()] = Array.isArray(v) ? v.join(k === 'set-cookie' ? '\n' : ', ') : String(v);
  }
  return out;
}

/**
 * @param {string} base for example http://127.0.0.1:41234
 * @param {{maxSockets?: number}} [o]
 * @returns {((req: object, o?: {signal?: AbortSignal}) => Promise<object>) & {close: () => void, agent: http.Agent}}
 *   aborting `signal` closes the connection: a request that nobody waits for
 *   any more must not keep one of the `maxSockets`
 */
export function httpUpstream(base, { maxSockets = 64 } = {}) {
  const u = new URL(base);
  const agent = new http.Agent({ keepAlive: true, maxSockets, maxFreeSockets: 16 });
  const call = (req, { signal } = {}) => new Promise((resolve, reject) => {
    const r = http.request({ host: u.hostname, port: u.port, method: req.method, path: req.url, headers: { ...req.headers, host: req.host || u.host }, agent, signal }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: flattenHeaders(res.headers), body: Buffer.concat(chunks) }));
      res.on('error', (e) => reject(new UpstreamError(e.message, 'reset')));
    });
    r.on('error', (e) => reject(new UpstreamError(`${base}: ${e.message}`, e.code === 'ECONNREFUSED' ? 'connect' : 'reset')));
    r.end(req.body ?? undefined);
  });
  call.close = () => agent.destroy();
  call.agent = agent;
  return call;
}

async function readBody(req, limit = 64 * 1024) {
  const chunks = [];
  let size = 0;
  try {
    // Past the limit the rest is read and thrown away: with an unread body in
    // it the connection could not carry the client's next request.
    for await (const c of req) {
      size += c.length;
      if (size <= limit) chunks.push(c);
    }
  } catch {
    throw Object.assign(new Error('the body broke off'), { status: 400 }); // the client went away, which is not a fault of this server
  }
  if (size > limit) throw Object.assign(new Error('body too large'), { status: 413 });
  return Buffer.concat(chunks);
}

function writeResponse(res, out, extra = {}) {
  const headers = {};
  for (const [k, v] of Object.entries(out.headers ?? {})) if (!HOP.has(k) && v !== undefined) headers[k] = k === 'set-cookie' ? String(v).split('\n') : v;
  const body = out.body == null ? null : Buffer.isBuffer(out.body) ? out.body : Buffer.from(String(out.body));
  Object.assign(headers, extra);
  // A HEAD answer has no body, but its Content-Length is the one a GET would get.
  if (out.status !== 304 && out.status !== 204) headers['content-length'] = out.contentLength ?? (body ? body.length : 0);
  res.writeHead(out.status, headers);
  res.end(out.status === 304 || out.status === 204 ? undefined : body ?? undefined);
}

function json(res, status, value, extra = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(body), 'cache-control': 'no-store', ...extra });
  res.end(body);
}

/**
 * The origin over HTTP. `origin.down === 'refuse'` resets the connection.
 * @param {import('./origin.js').Origin} origin
 */
export function createOriginServer(origin) {
  const server = http.createServer(async (req, res) => {
    try {
      const body = req.method === 'GET' || req.method === 'HEAD' ? null : await readBody(req);
      const out = await origin.handle({ method: req.method, host: req.headers.host, url: req.url, headers: flattenHeaders(req.headers), body });
      writeResponse(res, req.method === 'HEAD' ? { ...out, body: null, contentLength: out.body?.length ?? 0 } : out);
    } catch (err) {
      if (err instanceof UpstreamError) req.socket.destroy();
      else json(res, err.status ?? 500, { error: err.message });
    }
  });
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  return server;
}

/**
 * The request target as a URL, or a 400. `new URL` throws on a target such
 * as `//`, and a Host such as `news.example/articles` could pass for a part
 * of another page's cache key.
 */
function targetOf(req) {
  const problem = !URL.canParse(req.url, 'http://local') ? 'bad request target'
    : !/^[A-Za-z0-9._:[\]-]*$/.test(req.headers.host ?? '') ? 'bad Host header' : null;
  if (problem) throw Object.assign(new Error(problem), { status: 400 });
  return new URL(req.url, 'http://local');
}

/** Fixed route labels for metrics (never a URL). */
export function routeOf(path) {
  if (path === '/health') return 'health';
  if (path === '/metrics') return 'metrics';
  if (path.startsWith('/_cdn/')) return 'admin';
  return 'content';
}

/**
 * The front of one tier.
 * @param {object} o
 * @param {(req: object) => Promise<object>} o.handle Pop.handle or EdgeCache.handle
 * @param {import('./metrics.js').Registry} o.registry
 * @param {object} o.metrics from registerCdnMetrics
 * @param {string} o.tier label for the latency histogram
 * @param {object} [o.logger]
 * @param {() => object} [o.health]
 * @param {Record<string, (body: object, url: URL) => Promise<object>|object>|null} [o.admin] POST/GET /_cdn/<name>
 * @param {string|null} [o.adminToken] required in X-Admin-Token for /_cdn/; without one every admin call is refused
 */
export function createFrontHandler({ handle, registry, metrics, tier, logger = silentLogger, health = () => ({}), admin = null, adminToken = null }) {
  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers['x-request-id']);
    let url = null;
    let route = 'content';
    let status = 500;
    let cache = '';
    try {
      url = targetOf(req);
      route = routeOf(url.pathname);
      if (route === 'health') {
        status = 200;
        return json(res, 200, { status: 'ok', tier, ...health() });
      }
      if (route === 'metrics') {
        status = 200;
        const text = registry.render();
        res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
        return res.end(text);
      }
      if (route === 'admin') {
        const name = url.pathname.slice('/_cdn/'.length);
        if (!admin || !Object.hasOwn(admin, name)) {
          status = 404;
          return json(res, 404, { error: 'unknown admin endpoint' });
        }
        if (!adminToken || req.headers['x-admin-token'] !== adminToken) {
          status = 401;
          return json(res, 401, { error: 'X-Admin-Token required' });
        }
        let body = {};
        if (req.method === 'POST') {
          const raw = await readBody(req);
          try {
            body = raw.length ? JSON.parse(raw.toString('utf8')) : {};
          } catch {
            status = 400;
            return json(res, 400, { error: 'body must be JSON' });
          }
          if (body === null || typeof body !== 'object') {
            status = 400;
            return json(res, 400, { error: 'body must be a JSON object' });
          }
        }
        const out = await admin[name](body, url);
        status = out.status ?? 200;
        return json(res, status, out.body ?? out);
      }
      const body = req.method === 'GET' || req.method === 'HEAD' ? null : await readBody(req);
      const headers = flattenHeaders(req.headers);
      headers['x-request-id'] = requestId;
      const out = await handle({ method: req.method, host: req.headers.host ?? '', url: req.url, headers, body, id: requestId });
      status = out.status;
      cache = out.cache;
      writeResponse(res, out, { 'x-request-id': requestId });
    } catch (err) {
      status = err instanceof UpstreamError ? 502 : err.status ?? 500;
      if (!res.headersSent) json(res, status, { error: err.message });
      else res.destroy();
    } finally {
      const ms = performance.now() - started;
      metrics.http.inc({ tier, route, status: String(status) });
      if (route === 'content') {
        metrics.latency.observe({ tier, cache: cache || 'none' }, ms / 1000);
        logger.info('request', { requestId, tier, method: req.method, path: url ? url.pathname : req.url.split('?')[0], status, cache, ms: Math.round(ms * 100) / 100 });
      }
    }
  };
}

/** Closes a server and every keep-alive socket it still holds. */
export async function stopServer(server) {
  const closed = new Promise((resolve) => server.close(resolve));
  server.closeAllConnections?.();
  await closed;
}

/** Listens and returns the base URL. */
export async function listen(server, port = 0, host = '127.0.0.1') {
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  return `http://${host}:${server.address().port}`;
}
