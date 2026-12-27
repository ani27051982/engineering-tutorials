/**
 * HTTP on node:http with no framework: a generic server for the backends
 * (the monolith and each new service) and the facade's own server, which
 * adds /health, /metrics and a small admin API around Facade.handle.
 *
 * Facade endpoints:
 *   GET  /orders/:id, POST /orders, POST /orders/:id/cancel,
 *   GET  /customers/:id, PUT /customers/:id     routed to legacy or new
 *   GET  /health
 *   GET  /metrics                               Prometheus text, per backend and per route
 *   GET  /admin/rules                           the rule set in force and its history
 *   PUT  /admin/rules/:routeOrGroup             change a rule {mode, percent, tenants, shadowPercent, ...}
 *   POST /admin/rollback                        {scope: route | group | 'all'} instant rollback
 *   POST /admin/kill-switch                     {on: true|false}
 *   GET  /admin/shadow                          mismatch report with recent diffs
 *   GET  /admin/migration                       CDC position, lag, drift, dead letters
 *   POST /admin/verify                          checksums per key range, both tables
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { HttpError } from './errors.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';

const MAX_BODY = 16 * 1024;

/**
 * Reads a JSON body (or none). 415 for another content type, 413 when too
 * big, 400 when not valid JSON. When it stops early the rest is read and
 * dropped: closing the socket with unread data (what a plain for-await does)
 * resets the connection before the client has read the 413.
 * @returns {Promise<any>} undefined when there is no body
 */
export async function readBody(req) {
  const chunks = [];
  let size = 0;
  for await (const c of req.iterator({ destroyOnReturn: false })) {
    size += c.length;
    if (size > MAX_BODY) {
      setImmediate(() => req.resume()); // once the iterator has let go of the stream
      throw new HttpError(413, 'request body too large');
    }
    chunks.push(c);
  }
  if (size === 0) return undefined;
  if (!(req.headers['content-type'] ?? '').startsWith('application/json')) throw new HttpError(415, 'Content-Type must be application/json');
  try {
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new HttpError(400, 'body is not valid JSON');
  }
}

/** Writes a JSON answer. */
export function sendJson(res, status, value, headers = {}) {
  const body = value === null || value === undefined ? '' : JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...headers });
  res.end(body);
}

const pathOf = (url) => url.split('?')[0];

/**
 * A server around an app with `handle({method, path, headers, body})`:
 * the monolith or one new service, each on its own port.
 * @param {{handle: Function}} app
 * @returns {http.Server}
 */
export function createAppServer(app) {
  const server = http.createServer(async (req, res) => {
    try {
      const body = await readBody(req);
      const r = await app.handle({ method: req.method, path: pathOf(req.url), headers: req.headers, body });
      sendJson(res, r.status, r.body, r.headers);
    } catch (err) {
      if (res.headersSent) return res.end();
      if (err instanceof HttpError) sendJson(res, err.status, { error: err.message }, err.headers);
      else sendJson(res, 500, { error: 'internal error' });
    }
  });
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  return server;
}

/**
 * The facade's request handler.
 * @param {object} o
 * @param {import('./facade.js').Facade} o.facade
 * @param {import('./rules.js').RuleStore} o.rules
 * @param {import('./shadow.js').Shadower} [o.shadower]
 * @param {import('./metrics.js').Registry} o.registry
 * @param {{status(): object, verify(): object}} [o.migration]
 * @param {object} [o.logger]
 * @param {object} [o.metrics] facade metrics (rollbacks counter)
 * @param {() => object} [o.health]
 */
export function createFacadeHandler({ facade, rules, shadower = null, registry, migration = null, logger = silentLogger, metrics = null, health = () => ({}) }) {
  const httpRequests = registry.counter('http_requests_total', 'HTTP requests by handler (public, admin, health, metrics) and status.');

  async function admin(req, url, log) {
    const p = url.split('/').filter(Boolean);
    const method = req.method;
    if (p[1] === 'rules' && p.length === 2 && method === 'GET') return [200, { current: rules.current, history: rules.history.slice(-20) }];
    if (p[1] === 'rules' && p.length === 3 && method === 'PUT') {
      const patch = await readBody(req);
      if (!patch || typeof patch !== 'object') throw new HttpError(400, 'body must be a JSON object');
      const allowed = ['mode', 'percent', 'tenants', 'shadowPercent', 'shadowTarget', 'fallback'];
      for (const k of Object.keys(patch)) if (!allowed.includes(k)) throw new HttpError(400, `unknown field ${k}`);
      try {
        rules.update(p[2], patch, 'admin api');
      } catch (err) {
        throw new HttpError(400, err.message);
      }
      log.warn('rules changed', { scope: p[2], patch, ruleVersion: rules.current.version });
      return [200, { version: rules.current.version, routes: rules.current.routes }];
    }
    if (p[1] === 'rollback' && p.length === 2 && method === 'POST') {
      const body = (await readBody(req)) ?? {};
      // No body rolls everything back; a misspelt field must not.
      if (typeof body !== 'object') throw new HttpError(400, 'body must be a JSON object');
      for (const k of Object.keys(body)) if (k !== 'scope') throw new HttpError(400, `unknown field ${k}`);
      const scope = body.scope ?? 'all';
      try {
        rules.rollback(scope, 'admin api');
      } catch (err) {
        throw new HttpError(400, err.message);
      }
      metrics?.rollbacks.inc({ scope, reason: 'manual' });
      log.warn('rollback', { scope, ruleVersion: rules.current.version });
      return [200, { version: rules.current.version, routes: rules.current.routes }];
    }
    if (p[1] === 'kill-switch' && p.length === 2 && method === 'POST') {
      const body = (await readBody(req)) ?? {};
      if (typeof body.on !== 'boolean') throw new HttpError(400, '"on" must be true or false');
      rules.setKillSwitch(body.on, 'admin api');
      log.warn('kill switch', { on: body.on, ruleVersion: rules.current.version });
      return [200, { version: rules.current.version, killSwitch: rules.current.killSwitch }];
    }
    if (p[1] === 'shadow' && p.length === 2 && method === 'GET') return [200, shadower ? shadower.report() : { routes: {} }];
    if (p[1] === 'migration' && p.length === 2 && method === 'GET' && migration) return [200, migration.status()];
    if (p[1] === 'verify' && p.length === 2 && method === 'POST' && migration) return [200, migration.verify()];
    throw new HttpError(['rules', 'rollback', 'kill-switch', 'shadow', 'migration', 'verify'].includes(p[1]) ? 405 : 404, 'unknown admin endpoint or method');
  }

  return async (req, res) => {
    const requestId = requestIdFrom(req.headers['x-request-id']);
    const log = logger.child({ requestId });
    const url = req.url ?? '/';
    const path = pathOf(url);
    let handler = 'public';
    try {
      if (path === '/health') {
        handler = 'health';
        sendJson(res, 200, { status: 'ok', ruleVersion: rules.current.version, ...health() }, { 'X-Request-Id': requestId });
      } else if (path === '/metrics') {
        handler = 'metrics';
        if (req.method !== 'GET') throw new HttpError(405, 'use GET');
        const body = registry.render();
        res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
        res.end(body);
      } else if (path === '/admin' || path.startsWith('/admin/')) {
        handler = 'admin';
        const [status, body] = await admin(req, path, log);
        sendJson(res, status, body, { 'X-Request-Id': requestId });
      } else {
        const body = await readBody(req);
        const headers = { ...req.headers, 'x-request-id': requestId };
        const r = await facade.handle({ method: req.method, path, headers, body });
        sendJson(res, r.status, r.body, r.headers);
      }
    } catch (err) {
      if (res.headersSent) res.end();
      else if (err instanceof HttpError) sendJson(res, err.status, { error: err.message }, { ...err.headers, 'X-Request-Id': requestId });
      else {
        log.error('unhandled error', { error: String(err?.stack ?? err) });
        sendJson(res, 500, { error: 'internal error' }, { 'X-Request-Id': requestId });
      }
    }
    httpRequests.inc({ handler, status: String(res.statusCode) });
  };
}

/** Listens on host:port (0 = any free port) and resolves with the base URL. */
export function listen(server, port = 0, host = '127.0.0.1') {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => resolve(`http://${host}:${server.address().port}`));
  });
}

/**
 * Stops a server and every socket it holds (keep-alive ones included).
 * @param {http.Server} server
 */
export function stopServer(server) {
  return new Promise((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections();
  });
}
