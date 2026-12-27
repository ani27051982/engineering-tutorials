/**
 * The HTTP service: one Node process that plays a small fleet. It holds
 * `instances` shop instances (each with its own memory, exactly like
 * separate processes as far as state goes) behind an in-process
 * round-robin balancer, so `curl` shows the stateful bugs and the
 * stateless fixes on one port.
 *
 *   POST /login {"user":"ann"}           a session (cookie `session`, and in the body for curl)
 *   POST /logout
 *   GET  /whoami                          who you are and which instance answered
 *   GET  /cart                            send X-Cart-Version for read-your-writes
 *   POST /cart/items {"sku":"sku-1"}      answers X-Cart-Version
 *   POST /checkout                        waits for the (fake) payment call
 *   GET  /products/{sku}                  price, through each instance's cache
 *   PUT  /products/{sku} {"price":4999}   admin: change a price (invalidates caches)
 *   POST /uploads {"name","content"}      store a file; GET /uploads/{id} reads it back
 *   GET  /health                          liveness (200 while the process runs)
 *   GET  /ready                           readiness (503 once draining)
 *   GET  /metrics                         Prometheus text format
 *   GET  /admin/instances                 the fleet: state, served, config version
 *   POST /admin/scale {"instances":6}     boot or drain instances (graceful)
 *   POST /admin/cron                      run one reminder tick on every instance
 *   PUT  /admin/config {"rateLimit":10}   change the shared config
 *
 * Every response carries X-Request-Id, and X-Instance when a shop instance
 * answered; every request is logged as one JSON line with both. Admin
 * routes need X-Admin-Token.
 * @module http
 *
 * Author: Animesh Kumar Dubey
 */

import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { createShared, PRESETS, ReminderSink, ShopInstance, writeConfig } from './app.js';
import { realClock } from './clock.js';
import { idFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { KVStore, newCtx, ObjectStore } from './store.js';
import { Keyring } from './tokens.js';

/** Real timers, wall-clock time (token iat/exp are epoch seconds). */
export const wallClock = Object.freeze({ now: () => Date.now(), after: realClock.after, cancel: realClock.cancel });

/** Stopped instances whose request count stays in /metrics (one series each). */
const KEEP_STOPPED = 64;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** The in-process fleet and its balancer. */
export class Gateway {
  /**
   * @param {object} o
   * @param {'stateful'|'stateless'|'tokens'} [o.mode]
   * @param {object} [o.options] overrides of the preset
   * @param {number} [o.instances]
   * @param {number} [o.paymentMs]
   * @param {number} [o.hcIntervalMs] how often the balancer refreshes its rotation
   * @param {number} [o.preStopMs] keep serving this long after readiness goes false
   * @param {number} [o.drainTimeoutMs]
   * @param {object} [o.config] initial shared config (rateLimit, windowMs, ...)
   * @param {number} [o.replicaLagMs] how far the store's replicas trail (try 300 with curl)
   * @param {string} [o.keySeed] token signing key seed
   * @param {object} [o.logger]
   */
  constructor({ mode = 'stateless', options = {}, instances = 4, paymentMs = 50, hcIntervalMs = 200, preStopMs = 500, drainTimeoutMs = 10_000, config = {}, replicaLagMs = 0, keySeed = randomBytes(16).toString('hex'), logger = silentLogger } = {}) {
    if (!PRESETS[mode]) throw new RangeError('mode: stateful, stateless or tokens');
    const store = new KVStore({ clock: wallClock, trackKeys: true, replicaLagMs });
    writeConfig(store, config);
    this.mode = mode;
    this.options = { ...PRESETS[mode], ...options };
    this.shared = createShared({
      clock: wallClock, store, objects: new ObjectStore(), keyring: new Keyring({ seed: keySeed }),
      newId: () => randomBytes(16).toString('base64url'), sink: new ReminderSink(), paymentMs,
    });
    Object.assign(this, { hcIntervalMs, preStopMs, drainTimeoutMs, logger });
    this.members = [];
    this.rotation = [];
    this.rr = 0;
    this.seq = 0;
    this.stats = { hops: 0, objectHops: 0, refused: 0, cut: 0, drained: 0, cronRuns: {} };
    this.retired = { sessions: { hit: 0, miss: 0, revoked: 0, invalid: 0 }, storeErrors: 0, rateLimitFailOpen: 0, rateLimited: 0, delivered: 0, publishFailed: 0 };
    this.stopped = []; // [{id, served}], the last KEEP_STOPPED
    for (let i = 0; i < instances; i++) this.#boot();
    this.#refresh();
    this.timer = setInterval(() => this.#refresh(), hcIntervalMs);
    this.timer.unref();
  }

  #boot() {
    const id = `i-${++this.seq}`;
    const m = { id, inst: new ShopInstance(id, this.shared, this.options).start(), ready: true, accepting: true, inflight: 0, served: 0, idle: null };
    this.members.push(m);
    return m;
  }

  /** The balancer's health check: the rotation is the ready members. */
  #refresh() {
    this.rotation = this.members.filter((m) => m.ready);
  }

  /** Counters summed over every instance, including stopped ones. */
  get totals() {
    const t = structuredClone(this.retired);
    for (const m of this.members) {
      const c = m.inst.counts;
      for (const k of Object.keys(t.sessions)) t.sessions[k] += c.sessions[k];
      t.storeErrors += c.storeErrors;
      t.rateLimitFailOpen += c.rateLimitFailOpen;
      t.rateLimited += c.rateLimited;
      t.delivered += c.delivered;
      t.publishFailed += c.publishFailed;
    }
    return t;
  }

  /**
   * Routes one request to an instance and waits for its answer.
   * @param {object} req see ShopInstance.handle
   */
  async forward(req) {
    const r = this.rotation;
    if (r.length === 0) return { status: 503, body: { error: 'no healthy instance' }, instance: null };
    const m = r[this.rr++ % r.length];
    if (this.rr > 1e9) this.rr = 0;
    if (!m.accepting) {
      this.stats.refused++;
      return { status: 502, body: { error: 'connection refused' }, instance: m.id };
    }
    m.inflight++;
    try {
      let out = m.inst.handle(req);
      if (out.waitMs > 0) await sleep(out.waitMs);
      const up = m.inst.up;
      if (up && out.complete) out = out.complete();
      this.stats.hops += out.ctx.hops;
      this.stats.objectHops += out.ctx.objectHops;
      if (!up) {
        this.stats.cut++;
        return { status: 502, body: { error: 'connection reset' }, instance: m.id };
      }
      m.served++;
      return out;
    } finally {
      m.inflight--;
      if (m.inflight === 0 && m.idle) m.idle();
    }
  }

  /**
   * Drains one instance: readiness false, keep serving for preStopMs (the
   * balancer takes it out meanwhile), stop accepting, wait for in-flight
   * requests (up to drainTimeoutMs), stop.
   * @param {object} m member
   */
  async drain(m) {
    if (!m.ready) return;
    m.ready = false;
    this.logger.info('instance draining', { instance: m.id, inflight: m.inflight });
    await sleep(this.preStopMs);
    m.accepting = false;
    if (m.inflight > 0) {
      await Promise.race([new Promise((resolve) => { m.idle = resolve; }), sleep(this.drainTimeoutMs)]);
    }
    const cut = m.inflight;
    const c = m.inst.counts;
    for (const k of Object.keys(this.retired.sessions)) this.retired.sessions[k] += c.sessions[k];
    for (const k of ['storeErrors', 'rateLimitFailOpen', 'rateLimited', 'delivered', 'publishFailed']) this.retired[k] += c[k];
    this.stopped.push({ id: m.id, served: m.served });
    if (this.stopped.length > KEEP_STOPPED) delete this.stats.cronRuns[this.stopped.shift().id];
    m.inst.releaseLease();
    const lost = m.inst.stop();
    this.members = this.members.filter((x) => x !== m);
    this.#refresh();
    this.stats.drained++;
    this.logger.info('instance stopped', { instance: m.id, served: m.served, cutInFlight: cut, lostInMemory: lost });
  }

  /**
   * Boots or drains instances until `n` are ready.
   * @param {number} n
   * @returns {Promise<{booted: string[], drained: string[]}>}
   */
  async scaleTo(n) {
    const ready = this.members.filter((m) => m.ready);
    const booted = [];
    for (let i = ready.length; i < n; i++) booted.push(this.#boot().id);
    if (booted.length) this.#refresh();
    const victims = ready.slice(n).reverse();
    await Promise.all(victims.map((m) => this.drain(m)));
    return { booted, drained: victims.map((m) => m.id) };
  }

  /** One reminder tick on every live instance. */
  cronTick(tick) {
    let runs = 0;
    for (const m of this.members) {
      if (!m.inst.up) continue;
      const ok = m.inst.cronTick(tick);
      if (ok) {
        runs++;
        this.stats.cronRuns[m.id] = (this.stats.cronRuns[m.id] ?? 0) + 1;
      }
    }
    return runs;
  }

  /** Stops everything (process exit). */
  async close() {
    clearInterval(this.timer);
    for (const m of this.members) m.inst.stop();
  }
}

// ---------------------------------------------------------------------------
const SKU_PATH = /^\/products\/(sku-[0-9a-z]{1,16})$/;
const UPLOAD_PATH = /^\/uploads\/([A-Za-z0-9_-]{8,32})$/;

/** Fixed route labels for metrics (never an id). */
export function routeOf(method, path) {
  if (path === '/login') return 'login';
  if (path === '/logout') return 'logout';
  if (path === '/whoami') return 'whoami';
  if (path === '/cart') return 'cart_get';
  if (path === '/cart/items') return 'cart_add';
  if (path === '/checkout') return 'checkout';
  if (path.startsWith('/products/')) return method === 'PUT' ? 'product_put' : 'product_get';
  if (path === '/uploads') return 'upload_post';
  if (path.startsWith('/uploads/')) return 'upload_get';
  if (path === '/health') return 'health';
  if (path === '/ready') return 'ready';
  if (path === '/metrics') return 'metrics';
  if (path.startsWith('/admin/')) return 'admin';
  return 'other';
}

async function readJson(req, limit = 128 * 1024) {
  const chunks = [];
  let size = 0;
  for await (const c of req) {
    size += c.length;
    if (size > limit) throw Object.assign(new Error('body too large'), { status: 413 });
    chunks.push(c);
  }
  const raw = Buffer.concat(chunks).toString('utf8');
  if (!raw) return {};
  let v;
  try {
    v = JSON.parse(raw);
  } catch {
    throw Object.assign(new Error('body must be JSON'), { status: 400 });
  }
  if (v === null || typeof v !== 'object' || Array.isArray(v)) throw Object.assign(new Error('body must be a JSON object'), { status: 400 });
  return v;
}

function cookies(header) {
  const out = {};
  if (typeof header !== 'string') return out;
  for (const part of header.split(';')) {
    const i = part.indexOf('=');
    if (i > 0) out[part.slice(0, i).trim()] = part.slice(i + 1).trim();
  }
  return out;
}

/** Constant-time comparison; an empty admin token lets nobody in. */
function sameSecret(got, want) {
  if (typeof got !== 'string' || !want) return false;
  const digest = (s) => createHash('sha256').update(s).digest();
  return timingSafeEqual(digest(got), digest(want));
}

/**
 * The path of a request target. A client can send a target that is no URL
 * at all (`GET //`), and that must be a 400, not a crash.
 */
function pathOf(target) {
  try {
    return new URL(target, 'http://localhost').pathname;
  } catch {
    throw Object.assign(new Error('bad request target'), { status: 400 });
  }
}

/** The session the client sent: Authorization: Bearer, or the session cookie. */
export function sessionFrom(headers) {
  const auth = headers.authorization;
  if (typeof auth === 'string' && auth.startsWith('Bearer ')) return auth.slice(7).trim();
  return cookies(headers.cookie).session ?? null;
}

/**
 * @param {object} o
 * @param {Gateway} o.gateway
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<import('./observability.js').createMetrics>} o.metrics
 * @param {object} [o.logger]
 * @param {string} [o.adminToken]
 * @param {boolean} [o.trustForwardedFor] take the client IP from X-Forwarded-For (only behind exactly one trusted proxy that appends to it)
 * @param {{draining: boolean}} [o.lifecycle] process state (drain sets it)
 */
export function createHandler({ gateway, registry, metrics, logger = silentLogger, adminToken = 'dev-admin-token', trustForwardedFor = false, lifecycle = { draining: false } }) {
  const send = (res, status, body, headers = {}) => {
    const text = JSON.stringify(body);
    res.writeHead(status, {
      'content-type': 'application/json; charset=utf-8', 'content-length': Buffer.byteLength(text), 'cache-control': 'no-store',
      ...(lifecycle.draining ? { connection: 'close' } : {}), ...headers,
    });
    res.end(text);
  };

  return async (req, res) => {
    const started = performance.now();
    const requestId = idFrom(req.headers['x-request-id']);
    res.setHeader('x-request-id', requestId);
    const method = req.method;
    let route = 'other';
    let status = 500;
    let instance = null;
    metrics.inflight.inc({}, 1);
    try {
      const path = pathOf(req.url);
      route = routeOf(method, path);
      if (method === 'GET' && path === '/health') {
        status = 200;
        send(res, 200, { status: 'ok', mode: gateway.mode, instances: gateway.members.length, draining: lifecycle.draining });
        return;
      }
      if (method === 'GET' && path === '/ready') {
        const ready = !lifecycle.draining && gateway.rotation.length > 0;
        status = ready ? 200 : 503;
        send(res, status, { ready, draining: lifecycle.draining });
        return;
      }
      if (method === 'GET' && path === '/metrics') {
        metrics.ready.set({}, lifecycle.draining ? 0 : 1);
        const text = registry.render();
        status = 200;
        res.writeHead(200, { 'content-type': PROMETHEUS_CONTENT_TYPE, 'content-length': Buffer.byteLength(text) });
        res.end(text);
        return;
      }
      const isAdmin = sameSecret(req.headers['x-admin-token'], adminToken);
      if (path.startsWith('/admin/')) {
        if (!isAdmin) {
          status = 403;
          send(res, 403, { error: 'X-Admin-Token required' });
          return;
        }
        if (method === 'GET' && path === '/admin/instances') {
          status = 200;
          send(res, 200, { mode: gateway.mode, options: gateway.options, instances: gateway.members.map((m) => ({ id: m.id, ready: m.ready, accepting: m.accepting, inflight: m.inflight, served: m.served, configVersion: m.inst.cfg?.version ?? null })) });
          return;
        }
        if (method === 'POST' && path === '/admin/scale') {
          const body = await readJson(req);
          if (!Number.isInteger(body.instances) || body.instances < 1 || body.instances > 32) {
            status = 400;
            send(res, 400, { error: 'instances: 1 to 32' });
            return;
          }
          const r = await gateway.scaleTo(body.instances);
          status = 200;
          send(res, 200, { ...r, instances: gateway.members.map((m) => m.id) });
          return;
        }
        if (method === 'POST' && path === '/admin/cron') {
          const body = await readJson(req);
          const tick = Number.isInteger(body.tick) ? body.tick : Math.floor(Date.now() / 60_000);
          const runs = gateway.cronTick(tick);
          status = 200;
          send(res, 200, { tick, runs, mode: gateway.options.jobs });
          return;
        }
        if (method === 'PUT' && path === '/admin/config') {
          const body = await readJson(req);
          const cur = gateway.shared.store.view(newCtx()).get('config:shop')?.value ?? {};
          const next = { ...cur, version: (cur.version ?? 1) + 1 };
          if (Number.isInteger(body.rateLimit) && body.rateLimit > 0) next.rateLimit = body.rateLimit;
          if (Number.isInteger(body.windowMs) && body.windowMs >= 1000) next.windowMs = body.windowMs;
          writeConfig(gateway.shared.store, next);
          status = 200;
          send(res, 200, next);
          return;
        }
        status = 404;
        send(res, 404, { error: 'no such route' });
        return;
      }
      const known = ['/login', '/logout', '/whoami', '/cart', '/cart/items', '/checkout', '/uploads'].includes(path) || SKU_PATH.test(path) || UPLOAD_PATH.test(path);
      if (!known) {
        status = 404;
        send(res, 404, { error: 'no such route' });
        return;
      }
      const body = method === 'POST' || method === 'PUT' ? await readJson(req) : {};
      // The last entry is the one our own proxy added; the ones before it
      // are whatever the client wrote.
      const fwd = trustForwardedFor && typeof req.headers['x-forwarded-for'] === 'string' ? req.headers['x-forwarded-for'].split(',').at(-1).trim().slice(0, 64) : null;
      const cv = Number(req.headers['x-cart-version'] ?? cookies(req.headers.cookie).cv ?? 0);
      const out = await gateway.forward({
        method, path, body, session: sessionFrom(req.headers), ip: fwd || req.socket.remoteAddress || 'unknown',
        cartVersion: Number.isSafeInteger(cv) && cv >= 0 ? cv : 0, admin: isAdmin, requestId,
      });
      status = out.status;
      instance = out.instance;
      const headers = {};
      if (instance) headers['x-instance'] = instance;
      const setCookies = [];
      if (out.session) setCookies.push(`session=${out.session}; Path=/; HttpOnly; SameSite=Lax`);
      if (out.cartVersion) {
        headers['x-cart-version'] = String(out.cartVersion);
        setCookies.push(`cv=${out.cartVersion}; Path=/; SameSite=Lax`);
      }
      if (setCookies.length) headers['set-cookie'] = setCookies;
      send(res, status, out.session ? { ...out.body, session: out.session } : out.body, headers);
    } catch (err) {
      status = err.status ?? 500;
      if (status === 500) logger.error('unhandled', { requestId, error: String(err?.stack ?? err) });
      if (!res.headersSent) send(res, status, { error: status === 500 ? 'internal error' : err.message });
    } finally {
      metrics.inflight.inc({}, -1);
      const sec = (performance.now() - started) / 1000;
      metrics.requests.inc({ route, status: String(status) });
      metrics.latency.observe({ route }, sec);
      logger.info('request', { requestId, method, route, status, instance, ms: Math.round(sec * 100_000) / 100 });
    }
  };
}
