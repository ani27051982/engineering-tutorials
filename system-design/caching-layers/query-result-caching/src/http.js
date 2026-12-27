/**
 * The HTTP API on node:http. Reads go through the cache; writes go to the
 * table and reach the cache only through the change feed, exactly as writes
 * from another service would.
 *
 *   GET    /products, /products/count      a query (filters in the URL)
 *   POST   /products                       a new product
 *   PATCH  /products/:id                   change some fields
 *   DELETE /products/:id
 *   GET    /health, /metrics
 *   GET    /_cache/explain, /_cache/verify what an entry depends on; the oracle
 *   POST   /_cache/faults                  outage, stalled feed, lost message
 *
 * `/_cache/` needs the admin token.
 * @module http
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { DatabaseDown } from './database.js';
import { selectivity } from './footprint.js';
import { requestId } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { verify } from './oracle.js';
import { InvalidInput, normaliseQuery } from './query.js';

/** An answer that is not 200, thrown from anywhere below the handler. */
class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const FIELDS = new Set(['name', 'category', 'price', 'rating', 'stock']);
const PARAMS = new Set(['category', 'minPrice', 'maxPrice', 'inStock', 'sort', 'limit', 'offset']);
const SWITCH = new Map([['1', true], ['true', true], ['0', false], ['false', false]]);
const MAX_BODY = 10_000;

/**
 * `?category=shoes&maxPrice=5000&sort=-rating&inStock=1` to a query. An
 * unknown parameter is an error: ignoring a mistyped filter would answer a
 * different question and cache it. So is a parameter given twice, and an
 * `inStock` that is neither on nor off.
 */
export function parseQuery(params, kind) {
  const q = { kind };
  for (const [name, value] of params) {
    if (!PARAMS.has(name)) throw new InvalidInput(`unknown parameter ${name}`);
    if (Object.hasOwn(q, name)) throw new InvalidInput(`${name} is given twice`);
    if (name === 'category') q.category = value;
    else if (name === 'inStock') {
      if (!SWITCH.has(value)) throw new InvalidInput('inStock must be 1 or 0');
      q.inStock = SWITCH.get(value);
    } else if (name === 'sort') Object.assign(q, value.startsWith('-') ? { sort: value.slice(1), dir: -1 } : { sort: value });
    else q[name] = /^\d+$/.test(value) ? Number(value) : NaN;
  }
  return normaliseQuery(q);
}

async function readJson(req) {
  req.setEncoding('utf8'); // or a character whose bytes arrive in two pieces becomes two wrong ones
  let text = '';
  try {
    // Past the limit the rest is read and thrown away: with an unread body in
    // it the connection could not carry the client's next request.
    for await (const chunk of req) if (text.length <= MAX_BODY) text += chunk;
  } catch {
    throw new HttpError(400, 'the body broke off'); // the client went away, which is not a fault of this server
  }
  if (text.length > MAX_BODY) throw new HttpError(413, 'body too large');
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    throw new HttpError(400, 'body must be JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new HttpError(400, 'body must be a JSON object');
  return body;
}

/** A product body with known fields only; the server picks the id and derives `inStock`. */
async function readProduct(req) {
  const body = await readJson(req);
  for (const field of Object.keys(body)) if (!FIELDS.has(field)) throw new InvalidInput(`unknown field ${field}`);
  return body;
}

/** @returns {number} the X-Min-Lsn header, 0 when it is missing */
function minLsnOf(req, table) {
  const value = req.headers['x-min-lsn'];
  if (value === undefined) return 0;
  // A number from the future would send every read around the cache for nothing.
  if (!/^\d{1,15}$/.test(value) || Number(value) > table.lsn) throw new HttpError(400, 'X-Min-Lsn must be an LSN this server returned');
  return Number(value);
}

const statusOf = (err) => {
  if (err instanceof HttpError) return err.status;
  if (err instanceof InvalidInput) return 400;
  if (err instanceof DatabaseDown) return 503;
  return 500;
};

/**
 * @param {object} o
 * @param {import('./query-cache.js').QueryCache} o.cache
 * @param {import('./database.js').Database} o.db
 * @param {import('./feed.js').ChangeFeed} o.feed
 * @param {import('./metrics.js').Metrics} o.metrics
 * @param {(msg: string, fields: object) => void} o.log
 * @param {string} o.adminToken
 * @returns {http.Server}
 */
export function createServer({ cache, db, feed, metrics, log, adminToken }) {
  const { table } = db;

  const read = async (req, url, kind) => {
    const q = parseQuery(url.searchParams, kind);
    const a = await cache.read(q, { minLsn: minLsnOf(req, table) });
    const headers = { 'x-cache': a.source, 'x-lsn': a.lsn, 'x-applied-lsn': cache.applied, 'x-stale-ms': Math.ceil(a.staleMs) };
    return { source: a.source, headers, body: kind === 'count' ? { count: a.count } : { products: a.rows } };
  };

  const write = async (req, id) => {
    if (req.method === 'POST') {
      const c = table.insert(await readProduct(req));
      return { status: 201, headers: { 'x-lsn': c.lsn }, body: { lsn: c.lsn, product: c.new } };
    }
    const c = req.method === 'DELETE' ? table.remove(id) : table.update(id, await readProduct(req));
    if (!c) throw new HttpError(404, `no product ${id}`);
    return { headers: { 'x-lsn': c.lsn }, body: { lsn: c.lsn, product: c.new } };
  };

  const admin = async (req, url) => {
    if (req.headers['x-admin-token'] !== adminToken) throw new HttpError(401, 'X-Admin-Token required');
    const route = `${req.method} ${url.pathname}`;
    if (route === 'GET /_cache/verify') return { body: verify(cache) };
    if (route === 'GET /_cache/explain') {
      const kind = url.searchParams.get('kind') ?? 'list';
      url.searchParams.delete('kind');
      const key = cache.strategy.keyOf(parseQuery(url.searchParams, kind));
      const e = cache.entries.get(key);
      const f = e?.footprint;
      return { body: e && !cache.isExpired(e) ? { key, cached: true, lsn: e.lsn, stale: e.staleSince !== null, rowIds: e.ids, priceRange: [f.lo, f.hi], shareOfPrices: selectivity(f), boundary: f.boundary, first: f.first } : { key, cached: false } };
    }
    if (route === 'POST /_cache/faults') {
      const body = await readJson(req);
      if ('dbDown' in body) db.down = body.dbDown === true;
      if ('stallFeed' in body) body.stallFeed === true ? feed.stall() : feed.resume();
      if (body.loseNextChange === true) feed.lose.add(table.lsn + 1);
      return { body: { dbDown: db.down, feedStalled: feed.stalled } };
    }
    throw new HttpError(404, 'not found');
  };

  const handle = async (req) => {
    let url;
    try {
      url = new URL(req.url, 'http://localhost');
    } catch {
      throw new HttpError(400, 'bad request target'); // "//" is a request line a client can send, but not a URL
    }
    const path = url.pathname;
    const product = /^\/products\/(\d{1,15})$/.exec(path);
    if (path.startsWith('/_cache/')) return { route: 'admin', ...(await admin(req, url)) };
    if (req.method === 'GET' && path === '/products') return { route: 'list', ...(await read(req, url, 'list')) };
    if (req.method === 'GET' && path === '/products/count') return { route: 'count', ...(await read(req, url, 'count')) };
    if (req.method === 'POST' && path === '/products') return { route: 'write', ...(await write(req)) };
    if (product && (req.method === 'PATCH' || req.method === 'DELETE')) return { route: 'write', ...(await write(req, Number(product[1]))) };
    if (req.method === 'GET' && path === '/health') return { route: 'health', body: { status: 'ok', strategy: cache.strategy.name, entries: cache.entries.size, lsn: table.lsn, appliedLsn: cache.applied } };
    if (req.method === 'GET' && path === '/metrics') return { route: 'metrics', text: metrics.render() };
    throw new HttpError(404, 'not found');
  };

  return http.createServer(async (req, res) => {
    const started = performance.now();
    const id = requestId(req.headers['x-request-id']);
    let out;
    try {
      out = await handle(req);
    } catch (err) {
      const status = statusOf(err);
      // Only messages written for the client leave the server.
      out = { route: 'error', status, body: { error: status === 500 ? 'internal error' : err.message } };
      if (status === 500) log('error', { requestId: id, error: err.message });
    }
    const { route, status = 200, source = 'none' } = out;
    const text = out.text ?? JSON.stringify(out.body);
    res.writeHead(status, {
      'content-type': out.text === undefined ? 'application/json; charset=utf-8' : PROMETHEUS_CONTENT_TYPE,
      'content-length': Buffer.byteLength(text), 'cache-control': 'no-store', 'x-request-id': id, ...out.headers,
    });
    res.end(text);
    const ms = performance.now() - started;
    metrics.count('http_requests_total', 'HTTP answers by route and status.', { route, status });
    if (source !== 'none') metrics.time('query_duration_seconds', 'Time to answer a query, by source.', { source }, ms / 1000);
    log('request', { requestId: id, method: req.method, path: req.url.split('?')[0], status, cache: source, ms: Math.round(ms * 100) / 100 });
  });
}
