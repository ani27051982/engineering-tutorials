/**
 * The HTTP API of the shop: one Node process with every service in it
 * (carts, inventory, checkout saga, payments, orders, fulfilment), on real
 * timers. In production these are separate services; the code paths are
 * the same ones the simulation drives on a virtual clock.
 *
 * Who you are: `X-User-Id` (signed in) or `X-Guest-Id` (a guest cart). A
 * real shop takes the user id from the session; the header keeps curl
 * short.
 *
 *   GET  /products                          prices and cached availability
 *   GET  /cart                              cart, shown vs current prices
 *   POST /cart/items {"sku","qty"}          add (captures the shown price)
 *   PUT  /cart/items/{sku} {"qty"}          set a quantity (0 removes)
 *   POST /cart/merge {"guestId"}            login: merge the guest cart
 *   POST /checkout                          start (Idempotency-Key required): price, tax, promotions, hold stock
 *   POST /checkout/{id}/pay {"card"}        authorize, commit stock, create the order
 *   GET  /checkout/{id}                     saga state and steps done
 *   POST /checkout/{id}/cancel              release the holds
 *   GET  /orders/{id}                       one order (primary, always fresh)
 *   GET  /orders                            my orders (send X-Last-Order-Id for read-your-writes)
 *   GET  /recommendations                   switched off while checkout is protected
 *   GET  /health, GET /metrics
 *   admin (X-Admin-Token):
 *   PUT  /admin/products/{sku} {"priceCents"}         change a price
 *   POST /admin/ship                                  ship every pending shipment (captures)
 *   POST /admin/faults {"provider","lostResponse",...} payment processor faults ({} clears)
 *   POST /admin/degrade {"level": 1|0|null}           force degradation on, off, or back to auto
 *   GET  /admin/audit                                 invariants: oversold, open authorizations, lost events
 *
 * Every response carries X-Request-Id; every request is logged as one
 * JSON line with it, plus the checkout id and order id when there is one.
 * A 503 with Retry-After is worth sending again (with the same
 * Idempotency-Key); one without it is this checkout's final answer.
 * @module http
 *
 * Author: Animesh Kumar Dubey
 */

import { CheckoutError } from './checkout.js';
import { realClock } from './clock.js';
import { idFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE } from './metrics.js';
import { faultSchedule } from './payments.js';
import { createShop } from './shop.js';

const MAX_BODY = 64 * 1024;
const ID = /^[A-Za-z0-9_-]{1,64}$/;
const KEY = /^[A-Za-z0-9_-]{8,64}$/;

/** A shop on real timers with small, realistic latencies. */
export function createRealShop({ options = {}, latency = {}, logger = silentLogger } = {}) {
  let seq = 0;
  const boot = Date.now().toString(36);
  const exp = (mean) => -mean * Math.log(1 - Math.random());
  return createShop({
    clock: realClock, rng: Math.random, logger, newId: (prefix) => `${prefix}-${boot}-${(++seq).toString(36)}`,
    options: { slots: 64, ...options },
    latency: { payMs: () => 20 + exp(10), pricingMs: () => 1, taxMs: () => 2, recsMs: 30, relayDelayMs: 20, ...latency },
  });
}

class HttpError extends Error {
  constructor(status, code, message, details = {}) {
    super(message);
    Object.assign(this, { status, code, details });
  }

  toJSON() {
    return { error: this.code, message: this.message, ...this.details };
  }
}

const bad = (message) => new HttpError(400, 'BAD_REQUEST', message);

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    let chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        // Keep reading without keeping the bytes: destroying the socket
        // here would lose the 413. The answer closes the connection.
        chunks = [];
        reject(new HttpError(413, 'TOO_LARGE', 'body over 64 KB'));
      } else chunks.push(c);
    });
    req.on('end', () => {
      if (size > MAX_BODY) return undefined;
      if (size === 0) return resolve({});
      try {
        const v = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        if (v === null || typeof v !== 'object' || Array.isArray(v)) return reject(bad('body must be a JSON object'));
        resolve(v);
      } catch {
        reject(bad('body is not valid JSON'));
      }
    });
    req.on('error', reject);
  });
}

/** Saga times are on the monotonic clock; clients get wall-clock ISO times. */
const wallTime = (t) => (Number.isFinite(t) ? new Date(Date.now() + (t - realClock.now())).toISOString() : null);
const withWallTimes = (r) => (r && 'expiresAt' in r ? { ...r, expiresAt: wallTime(r.expiresAt) } : r);

/** Callback API to promise; store and checkout errors keep their status. */
const call = (fn) => new Promise((resolve, reject) => fn((err, r) => (err ? reject(err) : resolve(r))));

function owner(req, { userOnly = false } = {}) {
  const u = req.headers['x-user-id'];
  const g = req.headers['x-guest-id'];
  if (u !== undefined) {
    if (!ID.test(u)) throw bad('X-User-Id: 1 to 64 of A-Z a-z 0-9 _ -');
    return { userId: u };
  }
  if (userOnly) throw new HttpError(401, 'SIGN_IN', 'X-User-Id required (sign in)');
  if (g !== undefined) {
    if (!ID.test(g)) throw bad('X-Guest-Id: 1 to 64 of A-Z a-z 0-9 _ -');
    return { guestId: g };
  }
  throw new HttpError(401, 'WHO', 'send X-User-Id or X-Guest-Id');
}

function cartError(r) {
  if (r?.error === 'UNKNOWN_SKU') return new HttpError(404, r.error, 'no such product');
  if (r?.error === 'NOT_IN_CART') return new HttpError(404, r.error, 'that product is not in the cart');
  if (r?.error) return new HttpError(400, r.error, r.error === 'BAD_QTY' ? 'qty must be an integer from 1 to 10 (0 to remove)' : 'cart is full');
  return null;
}

/**
 * @param {object} o
 * @param {object} o.shop
 * @param {import('./metrics.js').Registry} o.registry
 * @param {ReturnType<typeof import('./observability.js').createMetrics>} o.metrics
 * @param {object} [o.logger]
 * @param {string} [o.adminToken]
 */
export function createHandler({ shop, registry, metrics, logger = silentLogger, adminToken = 'dev-admin-token' }) {
  // The product page reads availability through a 1 s cache, so a crowd on
  // a hot product costs one read of the counters per second, not one per view.
  const avail = { at: -Infinity, bySku: {} };
  const availability = () => {
    const now = Date.now();
    if (now - avail.at >= 1000) {
      for (const sku of shop.catalog.skus()) avail.bySku[sku] = shop.inventory.totals(sku).available;
      avail.at = now;
    }
    return avail.bySku;
  };

  const routes = [
    ['GET', /^\/health$/, 'health', async () => ({ status: 200, body: { status: 'ok' } })],
    ['GET', /^\/metrics$/, 'metrics', async () => ({ status: 200, text: registry.render(), type: PROMETHEUS_CONTENT_TYPE })],
    ['GET', /^\/products$/, 'products', async () => {
      const a = availability();
      return { status: 200, body: { products: shop.catalog.skus().map((sku) => {
        const p = shop.catalog.get(sku);
        return { sku, name: p.name, priceCents: p.priceCents, available: a[sku] ?? 0, ...(p.limitPerUser ? { limitPerUser: p.limitPerUser } : {}) };
      }) } };
    }],
    ['GET', /^\/cart$/, 'cart', async (ctx) => ({ status: 200, body: await call((cb) => shop.carts.get(owner(ctx.req), cb)) })],
    ['POST', /^\/cart\/items$/, 'cart_add', async (ctx) => {
      const who = owner(ctx.req);
      const b = await ctx.body();
      if (typeof b.sku !== 'string') throw bad('sku required');
      const r = await call((cb) => shop.carts.add(who, b.sku, b.qty ?? 1, cb));
      const e = cartError(r);
      if (e) throw e;
      return { status: 200, body: await call((cb) => shop.carts.get(who, cb)) };
    }],
    ['PUT', /^\/cart\/items\/([A-Za-z0-9_-]{1,64})$/, 'cart_set', async (ctx, sku) => {
      const who = owner(ctx.req);
      const b = await ctx.body();
      const e = cartError(await call((cb) => shop.carts.setQty(who, sku, b.qty, cb)));
      if (e) throw e;
      return { status: 200, body: await call((cb) => shop.carts.get(who, cb)) };
    }],
    ['POST', /^\/cart\/merge$/, 'cart_merge', async (ctx) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      const b = await ctx.body();
      if (typeof b.guestId !== 'string' || !ID.test(b.guestId)) throw bad('guestId required');
      const r = await call((cb) => shop.carts.merge(b.guestId, userId, cb));
      return { status: 200, body: { ...r, cart: await call((cb) => shop.carts.get({ userId }, cb)) } };
    }],
    ['POST', /^\/checkout$/, 'checkout_start', async (ctx) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      const key = ctx.req.headers['idempotency-key'];
      if (typeof key !== 'string' || !KEY.test(key)) throw bad('Idempotency-Key header required: 8 to 64 of A-Z a-z 0-9 _ -');
      const b = await ctx.body();
      const r = await call((cb) => shop.withSlot((done) => shop.checkout.start({
        userId, idempotencyKey: key, address: b.address, shippingOption: b.shippingOption, promoCodes: b.promoCodes,
        acceptedTotalCents: b.acceptedTotalCents, requestId: ctx.requestId,
      }, done), cb));
      ctx.log.checkoutId = r.checkoutId;
      ctx.log.orderId = r.orderId;
      return { status: r.replay ? 200 : 201, body: withWallTimes(r) };
    }],
    ['POST', /^\/checkout\/([A-Za-z0-9_.-]{1,140})\/pay$/, 'checkout_pay', async (ctx, checkoutId) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      const b = await ctx.body();
      if (b.card !== undefined && !['ok', 'declined'].includes(b.card)) throw bad('card: "ok" or "declined" (a test card)');
      ctx.log.checkoutId = checkoutId;
      const r = await call((cb) => shop.withSlot((done) => shop.checkout.pay({ checkoutId, userId, card: b.card ?? 'ok', requestId: ctx.requestId }, done), cb));
      ctx.log.orderId = r.orderId;
      return { status: 200, body: r };
    }],
    ['GET', /^\/checkout\/([A-Za-z0-9_.-]{1,140})$/, 'checkout_status', async (ctx, checkoutId) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      ctx.log.checkoutId = checkoutId;
      return { status: 200, body: withWallTimes(await call((cb) => shop.checkout.status(userId, checkoutId, cb))) };
    }],
    ['POST', /^\/checkout\/([A-Za-z0-9_.-]{1,140})\/cancel$/, 'checkout_cancel', async (ctx, checkoutId) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      ctx.log.checkoutId = checkoutId;
      return { status: 200, body: await call((cb) => shop.checkout.cancel(userId, checkoutId, cb)) };
    }],
    ['GET', /^\/orders\/([A-Za-z0-9_-]{1,64})$/, 'order', async (ctx, orderId) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      ctx.log.orderId = orderId;
      const order = await call((cb) => shop.orders.get(orderId, cb));
      if (!order || order.userId !== userId) throw new HttpError(404, 'NOT_FOUND', 'no such order');
      return { status: 200, body: { ...order, createdAt: wallTime(order.createdAt) } };
    }],
    ['GET', /^\/orders$/, 'orders', async (ctx) => {
      const { userId } = owner(ctx.req, { userOnly: true });
      const last = ctx.req.headers['x-last-order-id'];
      if (last !== undefined && !ID.test(last)) throw bad('X-Last-Order-Id: an order id');
      return { status: 200, body: await call((cb) => shop.orders.myOrders(userId, last, cb)) };
    }],
    ['GET', /^\/recommendations$/, 'recommendations', async () => {
      const r = await call((cb) => shop.recommendations(cb));
      return { status: 200, body: r };
    }],
    ['PUT', /^\/admin\/products\/([A-Za-z0-9_-]{1,64})$/, 'admin_price', async (ctx, sku) => {
      ctx.admin();
      const b = await ctx.body();
      if (!shop.catalog.has(sku)) throw new HttpError(404, 'UNKNOWN_SKU', 'no such product');
      if (!Number.isSafeInteger(b.priceCents) || b.priceCents <= 0) throw bad('priceCents: a positive integer');
      const p = shop.catalog.setPrice(sku, b.priceCents);
      return { status: 200, body: { sku, priceCents: p.priceCents, priceVersion: p.priceVersion } };
    }],
    ['POST', /^\/admin\/ship$/, 'admin_ship', async (ctx) => {
      ctx.admin();
      // Let the outbox relay publish what is written, so every order so far is shippable.
      for (let i = 0; i < 100 && shop.stores.orders.outboxPending > 0; i++) await new Promise((r) => setTimeout(r, 20));
      await new Promise((r) => setTimeout(r, 30));
      return { status: 200, body: { shipped: shop.fulfilment.shipAll() } };
    }],
    ['POST', /^\/admin\/faults$/, 'admin_faults', async (ctx) => {
      ctx.admin();
      const b = await ctx.body();
      const p = shop.providers.find((x) => x.name === (b.provider ?? 'A'));
      if (!p) throw bad('provider: A or B');
      const f = {};
      for (const k of ['lostResponse', 'lostRequest', 'error']) {
        if (b[k] === undefined) continue;
        if (typeof b[k] !== 'number' || b[k] < 0 || b[k] > 1) throw bad(`${k}: a probability from 0 to 1`);
        f[k] = b[k];
      }
      if (b.slowMs !== undefined) {
        if (!Number.isInteger(b.slowMs) || b.slowMs < 0 || b.slowMs > 10_000) throw bad('slowMs: 0 to 10000');
        f.slowMs = b.slowMs;
      }
      p.faults = Object.keys(f).length ? faultSchedule(Math.random, [[-Infinity, Infinity, f]]) : () => ({ mode: 'ok' });
      return { status: 200, body: { provider: p.name, faults: f } };
    }],
    ['POST', /^\/admin\/degrade$/, 'admin_degrade', async (ctx) => {
      ctx.admin();
      const b = await ctx.body();
      if (![0, 1, null].includes(b.level)) throw bad('level: 1 (recommendations off), 0 (on) or null (automatic)');
      shop.degrader.force(b.level);
      return { status: 200, body: { level: shop.degrader.check(), manual: b.level } };
    }],
    ['GET', /^\/admin\/audit$/, 'admin_audit', async (ctx) => {
      ctx.admin();
      return { status: 200, body: { ...shop.audit(), funnel: shop.checkout.funnel, compensations: shop.checkout.compensations, payments: shop.payments.stats } };
    }],
  ];

  return async (req, res) => {
    const t0 = performance.now();
    const requestId = idFrom(req.headers['x-request-id']);
    const log = { requestId, method: req.method, path: req.url.slice(0, 200) };
    let route = 'unknown';
    let status = 500;
    let payload;
    let type = 'application/json';
    let final = false;
    try {
      // "//" and the like are not a URL: a client error, never a crash.
      if (!URL.canParse(req.url, 'http://localhost')) throw bad('the request target is not a valid path');
      const { pathname } = new URL(req.url, 'http://localhost');
      log.path = pathname;
      const matches = routes.filter(([, re]) => re.test(pathname));
      const hit = matches.find(([m]) => m === req.method);
      if (!hit) throw matches.length ? new HttpError(405, 'METHOD', 'method not allowed') : new HttpError(404, 'NOT_FOUND', 'no such route');
      const [, re, name, fn] = hit;
      route = name;
      let bodyP = null;
      const ctx = {
        req, requestId, log,
        body: () => (bodyP ??= readJson(req)),
        admin: () => {
          if (req.headers['x-admin-token'] !== adminToken) throw new HttpError(403, 'FORBIDDEN', 'X-Admin-Token required');
        },
      };
      const r = await fn(ctx, ...re.exec(pathname).slice(1));
      status = r.status;
      if (r.text !== undefined) {
        payload = r.text;
        type = r.type;
      } else payload = JSON.stringify(r.body);
    } catch (err) {
      const e = err instanceof HttpError || err instanceof CheckoutError ? err : err?.code === 'SHED' || err?.code === 'BUSY' ? new HttpError(503, err.code, 'overloaded, retry') : null;
      status = e?.status ?? 500;
      final = e?.final === true;
      payload = JSON.stringify(e ? e.toJSON() : { error: 'INTERNAL', message: 'internal error' });
      log.error = e ? e.code : 'INTERNAL';
      if (!e) logger.error('unhandled', { requestId, err: String(err?.stack ?? err) });
    }
    const ms = performance.now() - t0;
    metrics.requests.inc({ route, status: String(status) });
    metrics.latency.observe({ route }, ms / 1000);
    const headers = { 'content-type': type, 'x-request-id': requestId };
    // A checkout that failed for good answers the same again: no Retry-After.
    if (status === 503 && !final) headers['retry-after'] = '1';
    if (status === 413) headers.connection = 'close';
    res.writeHead(status, headers);
    res.end(payload);
    logger.info('request', { ...log, route, status, ms: Math.round(ms * 100) / 100 });
  };
}
