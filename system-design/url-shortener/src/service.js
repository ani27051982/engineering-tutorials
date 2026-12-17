/**
 * The HTTP service, on node:http with no framework.
 *
 *   POST /shorten       {"url": "...", "alias"?: "...", "permanent"?: bool} -> 201 {code, shortUrl, ...}
 *   GET  /:code         -> 302 (default) or 301 (permanent) redirect, records a click
 *   GET  /stats/:code   -> 200 {code, url, createdAt, permanent, clicks}
 *   GET  /health        -> 200 {status, cache}
 *
 * 301 vs 302: a 301 is cached by browsers, so repeat clicks never reach us.
 * That saves load but makes click analytics undercount and makes the link
 * impossible to retarget. This service defaults to 302 and lets the
 * creator opt into 301 for links that will never change.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import * as base62 from './base62.js';
import { systemClock } from './clock.js';
import { DuplicateKeyError } from './store.js';

/** Largest accepted request body. Long URLs exist, megabyte ones are abuse. */
export const MAX_BODY_BYTES = 8 * 1024;
/** Longest accepted target URL (the de-facto browser limit is ~2 KB). */
export const MAX_URL_LENGTH = 2048;
/** Custom aliases: letters, digits, '-' and '_', 4 to 32 characters. */
export const ALIAS_PATTERN = /^[A-Za-z0-9_-]{4,32}$/;
/** Paths the service itself uses; an alias with these names would shadow a route. */
export const RESERVED_ALIASES = new Set(['shorten', 'stats', 'health', 'favicon.ico', 'robots.txt']);

/** An error that maps to an HTTP status. */
export class HttpError extends Error {
  /** @param {number} status @param {string} message */
  constructor(status, message) {
    super(message);
    this.status = status;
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
  return url.href;
}

/**
 * The service's logic, independent of the HTTP server so it can be unit
 * tested without sockets.
 */
export class UrlShortener {
  /**
   * @param {object} deps
   * @param {import('./store.js').CachedStore} deps.store
   * @param {{next(): bigint}} deps.ids unique ID source (SnowflakeGenerator)
   * @param {import('./analytics.js').ClickAnalytics} deps.analytics
   * @param {{now(): number}} [deps.clock]
   * @param {string} [deps.baseUrl] public prefix of short links
   */
  constructor({ store, ids, analytics, clock = systemClock, baseUrl = 'http://localhost' }) {
    Object.assign(this, { store, ids, analytics, clock });
    this.baseUrl = baseUrl.replace(/\/+$/, '');
  }

  /**
   * Creates a short link.
   * @param {{url: unknown, alias?: unknown, permanent?: unknown}} input
   * @returns {Promise<{code: string, shortUrl: string, url: string, permanent: boolean, createdAt: string}>}
   * @throws {HttpError} 400 on bad input, 409 if the alias is taken
   */
  async shorten({ url, alias, permanent = false }) {
    const target = validateTargetUrl(url);
    if (typeof permanent !== 'boolean') throw new HttpError(400, '"permanent" must be a boolean');
    let code;
    if (alias !== undefined) {
      if (typeof alias !== 'string' || !ALIAS_PATTERN.test(alias)) {
        throw new HttpError(400, 'alias must be 4-32 characters of letters, digits, "-" or "_"');
      }
      if (RESERVED_ALIASES.has(alias.toLowerCase())) throw new HttpError(400, `alias "${alias}" is reserved`);
      code = alias;
    } else {
      // A unique ID needs no "does this code exist?" read before writing,
      // unlike hashing the URL and truncating, which must handle collisions.
      code = base62.encode(this.ids.next());
    }
    const record = { code, url: target, permanent, createdAt: new Date(this.clock.now()).toISOString() };
    try {
      // Insert is conditional, so two users racing for one alias cannot
      // both win: check-then-insert would have a race window.
      await this.store.insert(record);
    } catch (err) {
      if (err instanceof DuplicateKeyError) throw new HttpError(409, `alias "${code}" is already taken`);
      throw err;
    }
    return { ...record, shortUrl: `${this.baseUrl}/${code}` };
  }

  /**
   * Resolves a code for a redirect and records the click.
   * @param {string} code
   * @param {{referrer?: string|null}} [details]
   * @returns {Promise<{url: string, status: 301|302}>}
   * @throws {HttpError} 404
   */
  async resolve(code, details = {}) {
    const record = await this.#find(code);
    this.analytics.record(code, details);
    return { url: record.url, status: record.permanent ? 301 : 302 };
  }

  /**
   * @param {string} code
   * @returns {Promise<object>} the link and its click summary
   * @throws {HttpError} 404
   */
  async stats(code) {
    const record = await this.#find(code);
    return { code, url: record.url, createdAt: record.createdAt, permanent: record.permanent, clicks: this.analytics.summary(code) };
  }

  async #find(code) {
    // Reject impossible codes before they cost a cache miss and a DB read:
    // bots probing random paths should not be able to drive DB load.
    if (!ALIAS_PATTERN.test(code) && !base62.isValid(code)) throw new HttpError(404, 'not found');
    const record = await this.store.get(code);
    if (!record) throw new HttpError(404, 'not found');
    return record;
  }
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

function sendJson(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

/**
 * Builds the request handler for a UrlShortener.
 * @param {UrlShortener} app
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app) {
  return async (req, res) => {
    try {
      const { pathname } = new URL(req.url, 'http://placeholder');
      if (pathname === '/shorten') {
        if (req.method !== 'POST') throw new HttpError(405, 'use POST');
        const created = await app.shorten(await readJson(req));
        res.setHeader('Location', created.shortUrl);
        return sendJson(res, 201, created);
      }
      if (req.method !== 'GET' && req.method !== 'HEAD') throw new HttpError(405, 'method not allowed');
      if (pathname === '/health') {
        return sendJson(res, 200, { status: 'ok', cache: app.store.stats ? app.store.stats() : null });
      }
      const stats = pathname.match(/^\/stats\/([^/]+)$/);
      if (stats) return sendJson(res, 200, await app.stats(decodeURIComponent(stats[1])));
      const redirect = pathname.match(/^\/([^/]+)$/);
      if (redirect) {
        const { url, status } = await app.resolve(decodeURIComponent(redirect[1]), { referrer: req.headers.referer ?? null });
        res.writeHead(status, {
          Location: url,
          // 301s may be cached by browsers for a day; 302s must not be, or
          // repeat clicks would bypass analytics.
          'Cache-Control': status === 301 ? 'public, max-age=86400' : 'private, no-store',
          'Content-Length': 0,
        });
        return res.end();
      }
      throw new HttpError(404, 'not found');
    } catch (err) {
      if (err instanceof HttpError) return sendJson(res, err.status, { error: err.message });
      if (err instanceof URIError) return sendJson(res, 400, { error: 'malformed path' });
      // Unknown errors: log for operators, but never leak internals to clients.
      console.error(err);
      return sendJson(res, 500, { error: 'internal error' });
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
