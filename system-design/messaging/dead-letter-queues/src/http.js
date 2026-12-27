/**
 * The HTTP API on node:http, no framework:
 *
 *   POST /orders                       publish one order event to `orders` (plays a producer: no
 *                                      schema check here, on purpose, so poison can be sent);
 *                                      202 with the message id, partition and offset
 *   GET  /orders/{id}                  what the fulfilment service applied, and whether the key is
 *                                      held (head in a retry tier or the DLQ) with records parked
 *   GET  /dlq                          open DLQ entries; filters ?kind= &errorClass= &stackHash=
 *                                      &key= &status= &limit=
 *   GET  /dlq/summary                  open entries grouped by fingerprint (kind, class, stack hash)
 *   GET  /dlq/{dlqId}                  one envelope, with how many records wait behind it
 *   GET  /health, GET /metrics
 *   POST /admin/redrive                start a redrive job {filter, fix, ratePerSec, workers, dryRun, maxMessages}
 *   GET  /admin/redrive/{jobId}        the job's progress
 *   POST /admin/dlq/{dlqId}/discard    drop one entry (and release what is parked behind it)
 *   POST /admin/downstream             {"down": bool} or {"warehouse": "w-3", "down": bool}
 *   POST /admin/consumers/pause|resume
 *   POST /admin/bug                    {"rate": 0.4} plays a bad deploy; {"rate": null} rolls back
 *
 * Admin routes need X-Admin-Token. Every request is logged as one JSON
 * line with its request id (X-Request-Id, or a new one), and the id is
 * carried in the message headers, so the same id appears on the line that
 * dead-letters the message and on the redrive that replays it.
 * @module http
 *
 * Author: Animesh Kumar Dubey
 */

import { createHash, timingSafeEqual } from 'node:crypto';
import { DeadLetterQueue } from './dlq.js';
import { KINDS } from './errors.js';
import { idFrom, silentLogger } from './log.js';
import { FIXES } from './messages.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { RedriveJob } from './redrive.js';

const ORDER_ID = /^ord-[0-9a-z]{1,16}$/;
const DLQ_ID = /^dlq-[0-9]{6,12}$/;
const JOB_ID = /^job-[0-9]{1,9}$/;
const HASH = /^[0-9a-f]{8}$/;
const CLASS = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;
const STATUSES = ['open', 'replaying', 'replayed', 'discarded', 'evicted', 'expired', 'any'];

/** Fixed route labels for metrics (never an id). */
export function routeOf(method, path) {
  if (path === '/orders') return 'orders_post';
  if (path.startsWith('/orders/')) return 'orders_get';
  if (path === '/dlq') return 'dlq_list';
  if (path === '/dlq/summary') return 'dlq_summary';
  if (path.startsWith('/dlq/')) return 'dlq_get';
  if (path === '/health') return 'health';
  if (path === '/metrics') return 'metrics';
  if (path.startsWith('/admin/')) return 'admin';
  return 'other';
}

/**
 * Compares two tokens in constant time (their digests have equal lengths,
 * whatever was sent). With no token set nothing matches, not even no header.
 */
function sameToken(given, wanted) {
  if (!wanted || !given) return false;
  const digest = (s) => createHash('sha256').update(s).digest();
  return timingSafeEqual(digest(given), digest(wanted));
}

const POST_ROUTES = new Set(['orders_post', 'admin']);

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
  return { status };
}

const bad = (message) => Object.assign(new Error(message), { status: 400 });

/** Reads and checks the DLQ filter from a query string or a JSON object. */
export function parseFilter(get) {
  const f = {};
  const kind = get('kind');
  if (kind !== null && kind !== undefined) {
    if (!KINDS.includes(kind) || kind === 'semantic') throw bad('kind: poison, transient or unknown');
    f.kind = kind;
  }
  const cls = get('errorClass');
  if (cls !== null && cls !== undefined) {
    if (typeof cls !== 'string' || !CLASS.test(cls)) throw bad('errorClass: a class name like SchemaError');
    f.errorClass = cls;
  }
  const sh = get('stackHash');
  if (sh !== null && sh !== undefined) {
    if (typeof sh !== 'string' || !HASH.test(sh)) throw bad('stackHash: 8 hex digits');
    f.stackHash = sh;
  }
  const key = get('key');
  if (key !== null && key !== undefined) {
    if (typeof key !== 'string' || !ORDER_ID.test(key)) throw bad('key: an order id like ord-1a2b');
    f.key = key;
  }
  return f;
}

const REDRIVE_FIELDS = ['filter', 'fix', 'ratePerSec', 'workers', 'dryRun', 'maxMessages'];
const FILTER_FIELDS = ['kind', 'errorClass', 'stackHash', 'key'];

/** A field nobody reads is a typo, and a typo here replays more than was meant. */
function onlyFields(o, allowed, what) {
  for (const k of Object.keys(o)) if (!allowed.includes(k)) throw bad(`${what} has no field ${JSON.stringify(k.slice(0, 40))}; known: ${allowed.join(', ')}`);
}

/**
 * @param {object} o
 * @param {import('./pipeline.js').Pipeline} o.pipeline
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<import('./observability.js').createMetrics>} o.metrics
 * @param {object} [o.logger] request logs
 * @param {string} [o.adminToken]
 * @param {number} [o.maxRedriveRate] the highest ratePerSec a job may ask for
 * @returns {(req: import('node:http').IncomingMessage, res: import('node:http').ServerResponse) => Promise<void>}
 */
export function createHandler({ pipeline: p, registry, metrics, logger = silentLogger, adminToken = 'dev-admin-token', maxRedriveRate = 2_000 }) {
  const routes = {
    async orders_post(req, res, _url, requestId) {
      const body = await readJson(req);
      if (body === null || typeof body !== 'object' || Array.isArray(body) || typeof body.orderId !== 'string' || !ORDER_ID.test(body.orderId)) {
        return json(res, 400, { error: 'body must be an object with an orderId like ord-1a2b (the key); the rest is checked by the consumer' });
      }
      const rec = p.publish(body, { requestId, producer: typeof req.headers['x-producer'] === 'string' ? req.headers['x-producer'].slice(0, 64) : 'http' });
      return json(res, 202, { messageId: rec.headers['message-id'], requestId, topic: rec.topic, partition: rec.partition, offset: rec.offset });
    },

    async orders_get(_req, res, url) {
      const id = url.pathname.slice('/orders/'.length);
      if (!ORDER_ID.test(id)) return json(res, 400, { error: 'order id must look like ord-1a2b' });
      const applied = p.downstream.order(id);
      const h = p.holds.get(id);
      const dlq = p.dlq.list({ key: id }, { limit: 10 }).entries.map((e) => ({ dlqId: e.dlqId, type: e.payload?.type, kind: e.error.kind, class: e.error.class }));
      if (!applied && !h && dlq.length === 0) return json(res, 404, { error: 'nothing applied, held or dead-lettered for this order (yet)' });
      return json(res, 200, { orderId: id, applied: applied ?? null, held: h ? { state: h.state, head: h.headId, parked: h.parked.length } : null, dlq });
    },

    async dlq_list(_req, res, url) {
      const q = url.searchParams;
      const filter = parseFilter((k) => q.get(k));
      const status = q.get('status') ?? 'open';
      if (!STATUSES.includes(status)) throw bad(`status: one of ${STATUSES.join(', ')}`);
      const limit = q.get('limit') === null ? 50 : Number(q.get('limit'));
      if (!Number.isInteger(limit) || limit < 1 || limit > 500) throw bad('limit: integer 1 to 500');
      const { total, entries } = p.dlq.list({ ...filter, status }, { limit });
      return json(res, 200, { total, returned: entries.length, entries: entries.map((e) => p.describe(e)) });
    },

    async dlq_summary(_req, res) {
      return json(res, 200, { depth: p.dlq.depth, oldestAgeSec: Math.round(p.dlq.oldestAgeMs()) / 1000, groups: p.dlq.summary(), stats: p.dlq.stats });
    },

    async dlq_get(_req, res, url) {
      const id = url.pathname.slice('/dlq/'.length);
      if (!DLQ_ID.test(id)) return json(res, 400, { error: 'DLQ id must look like dlq-000001' });
      const e = p.dlq.get(id);
      if (!e) return json(res, 404, { error: 'no such DLQ entry' });
      return json(res, 200, p.describe(e));
    },

    async health(_req, res) {
      return json(res, 200, {
        status: 'ok', strategy: p.strategy, parking: p.parking, partitions: p.partitions, tiers: p.tiers.map((t) => t.name),
        paused: p.manualPause, breakers: Object.fromEntries(p.breakers.map((b) => [b.name, b.state])), dlqDepth: p.dlq.depth, lag: p.lag(),
      });
    },

    async metrics(_req, res) {
      const text = registry.render();
      res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
      res.end(text);
      return { status: 200 };
    },

    async admin(req, res, url, requestId) {
      if (!sameToken(req.headers['x-admin-token'], adminToken)) return json(res, 401, { error: 'X-Admin-Token required' });
      const parts = url.pathname.split('/').filter(Boolean); // admin, ...
      if (req.method === 'GET' && parts[1] === 'redrive' && parts.length === 3) {
        const job = JOB_ID.test(parts[2]) ? p.jobs.get(parts[2]) : undefined;
        if (!job) return json(res, 404, { error: 'no such redrive job' });
        return json(res, 200, job.summary());
      }
      if (req.method !== 'POST') return json(res, 405, { error: 'POST only' });
      const body = await readJson(req);
      if (body === null || typeof body !== 'object' || Array.isArray(body)) throw bad('body must be a JSON object');
      if (parts[1] === 'redrive' && parts.length === 2) {
        onlyFields(body, REDRIVE_FIELDS, 'the redrive');
        const wanted = body.filter ?? {};
        if (typeof wanted !== 'object' || Array.isArray(wanted)) throw bad(`filter: an object with ${FILTER_FIELDS.join(', ')}`);
        onlyFields(wanted, FILTER_FIELDS, 'the filter');
        for (const [k, v] of Object.entries(wanted)) if (typeof v !== 'string') throw bad(`filter.${k}: a string (leave it out to match everything)`);
        const filter = parseFilter((k) => wanted[k]);
        const dryRun = body.dryRun ?? false;
        if (typeof dryRun !== 'boolean') throw bad('dryRun: true or false');
        const fix = body.fix ?? null;
        if (fix !== null && (typeof fix !== 'string' || !Object.hasOwn(FIXES, fix))) throw bad(`fix: one of ${Object.keys(FIXES).join(', ')}`);
        const ratePerSec = body.ratePerSec ?? 50;
        if (typeof ratePerSec !== 'number' || !(ratePerSec >= 1) || ratePerSec > maxRedriveRate) throw bad(`ratePerSec: 1 to ${maxRedriveRate} (a redrive must not take the downstream from live traffic)`);
        const workers = body.workers ?? 1;
        if (!Number.isInteger(workers) || workers < 1 || workers > 16) throw bad('workers: integer 1 to 16');
        const maxMessages = body.maxMessages ?? Infinity;
        if (maxMessages !== Infinity && (!Number.isInteger(maxMessages) || maxMessages < 1)) throw bad('maxMessages: a positive integer');
        const job = new RedriveJob({ pipeline: p, filter, fix, ratePerSec, workers, dryRun, maxMessages }).start();
        logger.info('redrive started', { requestId, job: job.id, filter, fix, ratePerSec, workers, dryRun: job.dryRun });
        return json(res, 202, job.summary(), { location: `/admin/redrive/${job.id}` });
      }
      if (parts[1] === 'dlq' && parts.length === 4 && parts[3] === 'discard') {
        if (!DLQ_ID.test(parts[2])) throw bad('DLQ id must look like dlq-000001');
        const e = p.discard(parts[2]);
        if (!e) return json(res, 404, { error: 'no open entry with that id' });
        logger.info('dlq entry discarded', { requestId, dlqId: e.dlqId, key: e.key });
        return json(res, 200, { dlqId: e.dlqId, status: e.status });
      }
      if (parts[1] === 'downstream' && parts.length === 2) {
        if (typeof body.down !== 'boolean') throw bad('body {"down": true|false} or {"warehouse": "w-3", "down": true|false}');
        if (body.warehouse !== undefined) {
          if (!/^w-[0-7]$/.test(body.warehouse)) throw bad('warehouse: w-0 to w-7');
          p.downstream.setWarehouseDown(body.warehouse, body.down);
        } else p.downstream.setDown(body.down);
        logger.warn('downstream fault', { requestId, down: body.down, warehouse: body.warehouse ?? 'all' });
        return json(res, 200, { down: p.downstream.down, warehousesDown: [...p.downstream.warehousesDown] });
      }
      if (parts[1] === 'consumers' && parts.length === 3 && (parts[2] === 'pause' || parts[2] === 'resume')) {
        p[parts[2]]();
        logger.warn(`consumers ${parts[2]}d`, { requestId });
        return json(res, 200, { paused: p.manualPause, lag: p.lag() });
      }
      if (parts[1] === 'bug' && parts.length === 2) {
        const rate = body.rate ?? null;
        if (rate !== null && (typeof rate !== 'number' || rate < 0 || rate > 1)) throw bad('body {"rate": 0 to 1} or {"rate": null}');
        p.setBug(rate);
        logger.warn('bad deploy', { requestId, rate });
        return json(res, 200, { bugRate: rate });
      }
      return json(res, 404, { error: 'unknown admin endpoint' });
    },
  };

  return async (req, res) => {
    const started = performance.now();
    let route = 'other';
    const requestId = idFrom(req.headers['x-request-id']);
    res.setHeader('x-request-id', requestId);
    let out = { status: 500 };
    try {
      // Inside the try: a target like `//` is not a URL, and an error out here would end the process.
      if (!URL.canParse(req.url, 'http://local')) throw bad('the request target is not a valid path');
      const url = new URL(req.url, 'http://local');
      route = routeOf(req.method, url.pathname);
      const fn = routes[route];
      const allowed = POST_ROUTES.has(route) ? req.method === 'POST' || (route === 'admin' && req.method === 'GET') : req.method === 'GET';
      if (!fn) out = json(res, 404, { error: 'not found' });
      else if (!allowed) out = json(res, 405, { error: 'method not allowed' });
      else out = await fn(req, res, url, requestId);
    } catch (err) {
      out = { status: err.status ?? 500 };
      if (!res.headersSent) json(res, out.status, { error: out.status === 500 ? 'internal error' : err.message });
      else res.destroy();
      if (out.status === 500) logger.error('request failed', { requestId, route, error: err.message });
    } finally {
      const s = (performance.now() - started) / 1000;
      metrics.http.inc({ route, status: String(out.status) });
      metrics.httpLatency.observe({ route }, s);
      if (route !== 'metrics' && route !== 'health') logger.info('request', { requestId, method: req.method, route, status: out.status, ms: Math.round(s * 100_000) / 100 });
    }
  };
}
