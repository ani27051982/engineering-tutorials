/**
 * The HTTP service, on node:http with no framework.
 *
 *   POST   /shorten       {"url", "alias"?, "permanent"?, "ttlSeconds"?} -> 201 {code, shortUrl, ...}
 *   GET    /:code         -> 302 (default) or 301 (permanent) redirect, records a click;
 *                            404 unknown, 410 expired / deleted / blocked, 429 rate limited
 *   GET    /stats/:code   -> 200 {code, url, createdAt, permanent, clicks}; 404, 410 and 429 as above
 *   DELETE /links/:code   -> 204 (needs "Authorization: Bearer <admin token>")
 *   GET    /health        -> 200 {status, cache}
 *   GET    /metrics       -> Prometheus text format
 *
 * 301 vs 302: a 301 is cached by browsers (here for a day, max-age=86400),
 * so repeat clicks within that day do not reach us. That saves load but
 * makes click analytics undercount, and a browser that has the redirect does
 * not notice for up to a day that the link was taken down. This service
 * defaults to 302 and lets the creator opt into 301 for links that will
 * never change.
 *
 * Every response carries an X-Request-Id (the caller's, when well formed),
 * and every request produces one structured log line with that id.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import { createHash, timingSafeEqual } from 'node:crypto';
import http from 'node:http';
import * as base62 from './base62.js';
import { systemClock } from './clock.js';
import { requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { DuplicateKeyError, StoreUnavailableError } from './store.js';

/** Largest accepted request body. Long URLs exist, megabyte ones are abuse. */
export const MAX_BODY_BYTES = 8 * 1024;
/** Longest accepted target URL (the de-facto browser limit is ~2 KB). */
export const MAX_URL_LENGTH = 2048;
/** Custom aliases: letters, digits, '-' and '_', 4 to 32 characters. */
export const ALIAS_PATTERN = /^[A-Za-z0-9_-]{4,32}$/;
/** Paths the service itself uses; an alias with these names would shadow a route. */
export const RESERVED_ALIASES = new Set(['shorten', 'stats', 'health', 'metrics', 'links', 'favicon.ico', 'robots.txt']);
/** Longest allowed link lifetime: 5 years. */
export const MAX_TTL_SECONDS = 5 * 365 * 86_400;
/** How many generated codes to try when one is taken (for example as a custom alias). */
export const MAX_CODE_ATTEMPTS = 5;

/** An error that maps to an HTTP status. */
export class HttpError extends Error {
  /** @param {number} status @param {string} message @param {object} [headers] extra response headers */
  constructor(status, message, headers = {}) {
    super(message);
    this.status = status;
    this.headers = headers;
  }
}

/**
 * Validates a target URL. Only absolute http(s) URLs are accepted:
 * redirecting to "javascript:" or "data:" URLs turns a shortener into a
 * phishing and XSS tool.
 * @param {unknown} raw
 * @returns {string} the normalised URL
 * @throws {HttpError} 400 when invalid
 */
export function validateTargetUrl(raw) {
  if (typeof raw !== 'string' || raw.length === 0) throw new HttpError(400, '"url" must be a non-empty string');
  if (raw.length > MAX_URL_LENGTH) throw new HttpError(400, `"url" is longer than ${MAX_URL_LENGTH} characters`);
  let url;
  try {
    url = new URL(raw);
  } catch {
    throw new HttpError(400, '"url" is not a valid absolute URL');
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') throw new HttpError(400, 'only http and https URLs can be shortened');
  // Checked again on the stored form: one character outside ASCII grows to
  // up to nine ("%E2%82%AC"), and a Location header that long breaks clients.
  if (url.href.length > MAX_URL_LENGTH) throw new HttpError(400, `"url" is longer than ${MAX_URL_LENGTH} characters once it is percent-encoded`);
  return url.href;
}

/**
 * The service's logic, independent of the HTTP server so it can be unit
 * tested without sockets.
 */
export class UrlShortener {
  /**
   * @param {object} deps
   * @param {object} deps.store async get/insert/delete (CachedStore, TieredReadCache)
   * @param {{next(): bigint}} [deps.ids] unique ID source (SnowflakeGenerator); used when `codes` is absent
   * @param {{next(): string}|{forUrl(url: string, attempt: number): string, maxAttempts: number}} [deps.codes]
   *   code source: sequential (KGS ranges) or hash-and-retry
   * @param {import('./analytics.js').ClickAnalytics} deps.analytics the click read model (for /stats)
   * @param {{record(code: string, details: object): void}} [deps.clicks] where clicks go (default: analytics directly)
   * @param {{now(): number}} [deps.clock]
   * @param {string} [deps.baseUrl] public prefix of short links
   * @param {{create?: import('./abuse.js').RateLimiter, redirect?: import('./abuse.js').RateLimiter}} [deps.limits]
   * @param {import('./abuse.js').DomainBlocklist} [deps.blocklist]
   * @param {string} [deps.adminToken] enables DELETE /links/:code
   * @param {Registry} [deps.metrics]
   * @param {object} [deps.logger]
   * @param {boolean} [deps.trustProxy=false] take the client IP from the last X-Forwarded-For entry
   */
  constructor({ store, ids, codes, analytics, clicks, clock = systemClock, baseUrl = 'http://localhost', limits = {}, blocklist = null, adminToken = null, metrics = new Registry(), logger = silentLogger, trustProxy = false }) {
    Object.assign(this, { store, ids, analytics, clock, limits, blocklist, adminToken, metrics, logger, trustProxy });
    this.clicks = clicks ?? analytics;
    // A unique ID needs no "does this code exist?" read before writing,
    // unlike hashing the URL and truncating, which must handle collisions.
    this.codes = codes ?? { kind: 'snowflake', next: () => base62.encode(this.ids.next()) };
    this.baseUrl = baseUrl.replace(/\/+$/, '');
    this.ownHost = safeHost(this.baseUrl);
    this.m = {
      created: metrics.counter('links_created_total', 'Short links created, by how the code was chosen.'),
      redirects: metrics.counter('redirects_total', 'Redirect lookups by outcome status.'),
      limited: metrics.counter('rate_limited_total', 'Requests rejected by the per-IP rate limiter.'),
      blocked: metrics.counter('blocked_domain_total', 'Create or redirect attempts to a blocked domain.'),
      hashRetries: metrics.counter('code_collision_retries_total', 'Codes that were already taken, so another one was tried.'),
    };
  }

  #limit(kind, ip, action = kind) {
    const limiter = this.limits[kind];
    if (!limiter || !ip) return;
    const { allowed, retryAfterSec } = limiter.take(ip);
    if (!allowed) {
      this.m.limited.inc({ action });
      throw new HttpError(429, 'too many requests', { 'Retry-After': String(retryAfterSec) });
    }
  }

  /**
   * Creates a short link.
   * @param {{url: unknown, alias?: unknown, permanent?: unknown, ttlSeconds?: unknown}} input
   * @param {{ip?: string}} [ctx] the caller, for rate limiting
   * @returns {Promise<{code: string, shortUrl: string, url: string, permanent: boolean, createdAt: string, expiresAt?: string}>}
   * @throws {HttpError} 400 bad input, 403 blocked domain, 409 alias taken, 429 rate limited
   */
  async shorten({ url, alias, permanent = false, ttlSeconds }, { ip } = {}) {
    this.#limit('create', ip);
    const target = validateTargetUrl(url);
    if (this.blocklist?.match(target)) {
      this.m.blocked.inc({ action: 'create' });
      throw new HttpError(403, 'the target domain is blocked');
    }
    // A short link to ourselves can form a redirect loop and hides the real target.
    if (this.ownHost && safeHost(target) === this.ownHost) throw new HttpError(400, 'cannot shorten a link to this shortener');
    if (typeof permanent !== 'boolean') throw new HttpError(400, '"permanent" must be a boolean');
    const now = this.clock.now();
    let expiresAt;
    if (ttlSeconds !== undefined) {
      if (!Number.isInteger(ttlSeconds) || ttlSeconds < 1 || ttlSeconds > MAX_TTL_SECONDS) {
        throw new HttpError(400, `"ttlSeconds" must be an integer from 1 to ${MAX_TTL_SECONDS}`);
      }
      expiresAt = new Date(now + ttlSeconds * 1000).toISOString();
    }
    const make = (code) => ({ code, url: target, permanent, createdAt: new Date(now).toISOString(), ...(expiresAt && { expiresAt }) });

    if (alias !== undefined) {
      if (typeof alias !== 'string' || !ALIAS_PATTERN.test(alias)) {
        throw new HttpError(400, 'alias must be 4-32 characters of letters, digits, "-" or "_"');
      }
      if (RESERVED_ALIASES.has(alias.toLowerCase())) throw new HttpError(400, `alias "${alias}" is reserved`);
      return this.#insert(make(alias), 'alias');
    }
    if (this.codes.forUrl) return this.#insertHashed(target, make, expiresAt);
    return this.#insertGenerated(make);
  }

  async #insert(record, kind) {
    try {
      // Insert is conditional, so two users racing for one alias cannot
      // both win: check-then-insert would have a race window.
      await this.store.insert(record);
    } catch (err) {
      if (err instanceof DuplicateKeyError) throw new HttpError(409, `alias "${record.code}" is already taken`);
      throw err;
    }
    this.m.created.inc({ kind });
    return { ...record, shortUrl: `${this.baseUrl}/${record.code}` };
  }

  /**
   * Generated codes are unique among themselves but share the name space
   * with custom aliases, so one can be taken already. The user did not ask
   * for that name: take the next code instead of answering 409.
   */
  async #insertGenerated(make) {
    for (let attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
      try {
        return await this.#insert(make(this.codes.next()), this.codes.kind ?? 'generated');
      } catch (err) {
        if (!(err instanceof HttpError) || err.status !== 409) throw err;
        this.m.hashRetries.inc();
      }
    }
    throw new HttpError(503, 'could not find a free code, try again', { 'Retry-After': '1' });
  }

  async #insertHashed(target, make, expiresAt) {
    for (let attempt = 0; attempt < this.codes.maxAttempts; attempt++) {
      const record = make(this.codes.forUrl(target, attempt));
      try {
        await this.store.insert(record);
        this.m.created.inc({ kind: 'hash' });
        return { ...record, shortUrl: `${this.baseUrl}/${record.code}` };
      } catch (err) {
        if (!(err instanceof DuplicateKeyError)) throw err;
      }
      // Taken: by the same URL and kind of redirect (dedupe, return it) or by another link (retry with the next salt).
      const existing = await this.store.get(record.code);
      if (existing && !existing.deleted && existing.url === target && existing.permanent === record.permanent && !existing.expiresAt && !expiresAt) {
        return { ...existing, shortUrl: `${this.baseUrl}/${existing.code}`, deduplicated: true };
      }
      this.m.hashRetries.inc();
    }
    throw new HttpError(503, 'could not find a free code, try again', { 'Retry-After': '1' });
  }

  /**
   * Resolves a code for a redirect and records the click.
   * @param {string} code
   * @param {{referrer?: string|null, ip?: string}} [details]
   * @returns {Promise<{url: string, status: 301|302}>}
   * @throws {HttpError} 404, 410, 429
   */
  async resolve(code, details = {}) {
    try {
      this.#limit('redirect', details.ip);
      const record = await this.#find(code);
      this.#checkLive(record);
      this.clicks.record(code, details);
      const status = record.permanent ? 301 : 302;
      this.m.redirects.inc({ status: String(status) });
      return { url: record.url, status };
    } catch (err) {
      this.m.redirects.inc({ status: String(err instanceof HttpError ? err.status : err instanceof StoreUnavailableError ? 503 : 500) });
      throw err;
    }
  }

  #checkLive(record) {
    if (record.expiresAt && Date.parse(record.expiresAt) <= this.clock.now()) throw new HttpError(410, 'this link has expired');
    // Checked on every redirect, so blocking a domain disables existing
    // links at once, even cached ones. The list is per instance: production
    // has to push a new entry to every one of them.
    if (this.blocklist?.match(record.url)) {
      this.m.blocked.inc({ action: 'redirect' });
      throw new HttpError(410, 'this link has been disabled');
    }
  }

  /**
   * @param {string} code
   * @param {{ip?: string}} [ctx] the caller, for rate limiting
   * @returns {Promise<object>} the link and its click summary
   * @throws {HttpError} 404, 410 for deleted links, 429
   */
  async stats(code, { ip } = {}) {
    // The same lookup as a redirect, so it takes from the same bucket:
    // otherwise a scan of unknown codes would simply move to /stats.
    this.#limit('redirect', ip, 'stats');
    const record = await this.#find(code);
    const out = { code, url: record.url, createdAt: record.createdAt, permanent: record.permanent, clicks: this.analytics.summary(code) };
    if (record.expiresAt) out.expiresAt = record.expiresAt;
    return out;
  }

  /**
   * Deletes a link (a tombstone stays, so the code is never reused).
   * @param {string} code
   * @throws {HttpError} 404
   */
  async remove(code) {
    if (!ALIAS_PATTERN.test(code) && !base62.isValid(code)) throw new HttpError(404, 'not found');
    if (!(await this.store.delete(code))) throw new HttpError(404, 'not found');
  }

  async #find(code) {
    // Reject impossible codes before they cost a cache miss and a DB read:
    // bots probing random paths should not be able to drive DB load.
    if (!ALIAS_PATTERN.test(code) && !base62.isValid(code)) throw new HttpError(404, 'not found');
    const record = await this.store.get(code);
    if (!record) throw new HttpError(404, 'not found');
    if (record.deleted) throw new HttpError(410, 'this link has been deleted');
    return record;
  }
}

/** Host and port, or null. "sho.rt." is the same host as "sho.rt", so dots at the end go. */
function safeHost(url) {
  try {
    const { hostname, port } = new URL(url);
    return `${hostname.replace(/\.+$/, '')}:${port}`;
  } catch {
    return null;
  }
}

/** Compares secrets in a time that does not tell how many characters were right. */
function sameSecret(a, b) {
  const digest = (s) => createHash('sha256').update(s).digest();
  return timingSafeEqual(digest(a), digest(b));
}

/**
 * Reads a JSON request body with a size limit.
 * @param {http.IncomingMessage} req
 * @returns {Promise<object>}
 */
async function readJson(req) {
  const type = req.headers['content-type'] ?? '';
  if (!type.startsWith('application/json')) throw new HttpError(415, 'Content-Type must be application/json');
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) throw new HttpError(413, 'request body too large');
    chunks.push(chunk);
  }
  let body;
  try {
    body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new HttpError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new HttpError(400, 'body must be a JSON object');
  return body;
}

function sendJson(res, status, value, headers = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { ...headers, 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

/**
 * The client address used for rate limiting. Behind a load balancer every
 * connection comes from the balancer, so X-Forwarded-For is used, but only
 * when the deployment says the proxy is trusted: otherwise any client could
 * pick its own "IP" and dodge the limit. A proxy APPENDS the address it saw
 * to whatever the client sent, so only the last entry is trustworthy (with
 * two trusted proxies in a row it would be the last but one).
 * @param {http.IncomingMessage} req
 * @param {boolean} trustProxy
 * @returns {string}
 */
export function clientIp(req, trustProxy) {
  const fwd = trustProxy ? req.headers?.['x-forwarded-for'] : undefined;
  const last = typeof fwd === 'string' ? fwd.split(',').at(-1).trim() : '';
  return last || (req.socket?.remoteAddress ?? 'unknown');
}

/** The path of a request target. Some targets ("//") are no URL at all: the client's mistake, so 400. */
function pathOf(target) {
  try {
    return new URL(target, 'http://placeholder').pathname;
  } catch {
    throw new HttpError(400, 'malformed path');
  }
}

/** Route name for metrics labels: bounded, never the raw path (unbounded label values overload Prometheus). */
function routeOf(pathname) {
  if (pathname === '/shorten') return 'shorten';
  if (pathname === '/health') return 'health';
  if (pathname === '/metrics') return 'metrics';
  if (pathname.startsWith('/stats/')) return 'stats';
  if (pathname.startsWith('/links/')) return 'delete';
  if (/^\/[^/]+$/.test(pathname)) return 'redirect';
  return 'other';
}

/**
 * Builds the request handler for a UrlShortener.
 * @param {UrlShortener} app
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app) {
  const metrics = app.metrics ?? new Registry();
  const requests = metrics.counter('http_requests_total', 'HTTP requests by route and status.');
  const duration = metrics.histogram('http_request_duration_seconds', 'HTTP request latency by route.');
  let seq = 0;
  const makeId = () => `req-${process.pid.toString(36)}-${(++seq).toString(36)}`;
  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers?.['x-request-id'], makeId);
    const log = app.logger ?? silentLogger;
    let route = 'other';
    let status = 500;
    res.setHeader('X-Request-Id', requestId);
    try {
      const pathname = pathOf(req.url);
      route = routeOf(pathname);
      if (pathname === '/shorten') {
        if (req.method !== 'POST') throw new HttpError(405, 'use POST');
        const created = await app.shorten(await readJson(req), { ip: clientIp(req, app.trustProxy) });
        res.setHeader('Location', created.shortUrl);
        status = 201;
        return sendJson(res, 201, created);
      }
      const del = pathname.match(/^\/links\/([^/]+)$/);
      if (del && req.method === 'DELETE') {
        if (!app.adminToken) throw new HttpError(403, 'deletion is disabled (no admin token configured)');
        if (!sameSecret(req.headers?.authorization ?? '', `Bearer ${app.adminToken}`)) throw new HttpError(401, 'missing or wrong admin token', { 'WWW-Authenticate': 'Bearer' });
        await app.remove(decodeURIComponent(del[1]));
        status = 204;
        res.writeHead(204);
        return res.end();
      }
      if (req.method !== 'GET' && req.method !== 'HEAD') throw new HttpError(405, 'method not allowed');
      if (pathname === '/health') {
        status = 200;
        return sendJson(res, 200, { status: 'ok', cache: app.store.stats ? app.store.stats() : null });
      }
      if (pathname === '/metrics') {
        const body = metrics.render();
        status = 200;
        res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
        return res.end(body);
      }
      const stats = pathname.match(/^\/stats\/([^/]+)$/);
      if (stats) {
        const value = await app.stats(decodeURIComponent(stats[1]), { ip: clientIp(req, app.trustProxy) });
        status = 200;
        return sendJson(res, 200, value);
      }
      const redirect = pathname.match(/^\/([^/]+)$/);
      if (redirect) {
        const result = await app.resolve(decodeURIComponent(redirect[1]), { referrer: req.headers?.referer ?? null, ip: clientIp(req, app.trustProxy) });
        status = result.status;
        res.writeHead(status, {
          Location: result.url,
          // 301s may be cached by browsers for a day; 302s must not be, or
          // repeat clicks would bypass analytics.
          'Cache-Control': status === 301 ? 'public, max-age=86400' : 'private, no-store',
          'Content-Length': 0,
        });
        return res.end();
      }
      throw new HttpError(404, 'not found');
    } catch (err) {
      if (err instanceof HttpError) {
        status = err.status;
        return sendJson(res, err.status, { error: err.message }, err.headers);
      }
      if (err instanceof URIError) {
        status = 400;
        return sendJson(res, 400, { error: 'malformed path' });
      }
      if (err instanceof StoreUnavailableError) {
        status = 503;
        return sendJson(res, 503, { error: 'temporarily unavailable, retry' }, { 'Retry-After': '1' });
      }
      // Unknown errors: log for operators, but never leak internals to clients.
      status = 500;
      if (log === silentLogger) console.error(err);
      else log.error('unhandled error', { requestId, error: String(err?.stack ?? err) });
      return sendJson(res, 500, { error: 'internal error' });
    } finally {
      const seconds = (performance.now() - started) / 1000;
      requests.inc({ route, status: String(status) });
      duration.observe({ route }, seconds);
      log.info('request', { requestId, method: req.method, route, status, ms: Math.round(seconds * 1e5) / 100 });
    }
  };
}

/**
 * Creates (but does not start) an http.Server for the app.
 * @param {UrlShortener} app
 * @returns {http.Server}
 */
export function createServer(app) {
  return http.createServer(createHandler(app));
}
