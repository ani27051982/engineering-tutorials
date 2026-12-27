/**
 * One instance of the shopping-cart service. The same code runs stateful
 * or stateless; each piece of state has a switch (`options`), so the
 * lesson can turn the stateful version into the stateless one step by
 * step and measure every step:
 *
 * | option      | stateful (in the process)            | stateless (outside the process)                        |
 * |-------------|---------------------------------------|---------------------------------------------------------|
 * | sessions    | `memory`: a Map of session ids         | `store`: `sess:{sid}` in the store, or `token`: signed  |
 * | cart        | `memory`: a Map per user               | `store`: `cart:{user}`, atomic update, versioned        |
 * | cartReads   | (local)                                | `primary`, `replica` (may be stale), `replica-ryw`      |
 * | rateLimit   | `local`: a sliding window per process  | `shared`: the same window, updated atomically in store  |
 * | uploads     | `disk`: the instance's own disk        | `object`: an object store every instance reads          |
 * | jobs        | `every`: each instance runs the cron   | `leader` (lease + fencing token) or `once` (claim/tick) |
 * | fanout      | `local`: only this process's sockets   | `pubsub`: publish, every instance delivers to its own   |
 * | cache       | `local`: price cache, never told       | `invalidate`: local cache + pub/sub invalidation        |
 * | config      | `baked`: read once at start            | `external`: read from the store, cached 5 s             |
 * | denyList    | (tokens only) `none`                   | `store` (lookup per request) or `pushed` (pub/sub,      |
 * |             |                                        | plus one read of the list when an instance starts)      |
 *
 * `handle(req)` is synchronous and returns the response plus the
 * per-request hop context. A checkout has to wait for the payment call: it
 * returns `waitMs` and `complete()`, which the caller runs after the wait
 * if the instance is still alive, and answers with what that returns. The
 * HTTP server and the virtual-clock simulation run exactly this code.
 * @module app
 *
 * Author: Animesh Kumar Dubey
 */

import { hash32 } from './hash.js';
import { newCtx, StoreUnavailable } from './store.js';
import { sessionClaims, SKEW_SEC, signToken, verifyToken } from './tokens.js';

/** The stateful starting point. */
export const STATEFUL = Object.freeze({
  sessions: 'memory', cart: 'memory', cartReads: 'primary', rateLimit: 'local', uploads: 'disk',
  jobs: 'every', fanout: 'local', cache: 'local', config: 'baked', denyList: 'none',
});

/** Fully stateless, sessions in the store. */
export const STATELESS = Object.freeze({
  sessions: 'store', cart: 'store', cartReads: 'replica-ryw', rateLimit: 'shared', uploads: 'object',
  jobs: 'leader', fanout: 'pubsub', cache: 'invalidate', config: 'external', denyList: 'none',
});

/** Fully stateless, sessions in signed tokens (deny list pushed by pub/sub). */
export const STATELESS_TOKENS = Object.freeze({ ...STATELESS, sessions: 'token', denyList: 'pushed' });

export const PRESETS = Object.freeze({ stateful: STATEFUL, stateless: STATELESS, tokens: STATELESS_TOKENS });

/** Defaults of the shared configuration (the `config:shop` key). */
export const DEFAULT_CONFIG = Object.freeze({ version: 1, rateLimit: 20, windowMs: 10_000, cacheTtlMs: 60_000 });

const LEASE = 'lease:reminders';
const USER = /^[a-z0-9][a-z0-9-]{0,31}$/;
const SKU = /^sku-[0-9a-z]{1,16}$/;
const FILE_ID = /^[A-Za-z0-9_-]{8,32}$/;

/** Base price of a product the catalog has no row for (stable per sku). */
export const basePrice = (sku) => 100 + (hash32(sku) % 9900);

/**
 * Writes the shared configuration (an operator or a config service would).
 * @param {import('./store.js').KVStore} store
 * @param {object} cfg
 */
export function writeConfig(store, cfg) {
  return store.view(newCtx()).set('config:shop', { ...DEFAULT_CONFIG, ...cfg });
}

/**
 * Records reminder-job runs. With fencing it refuses a stale leader (a
 * token lower than one it has seen) and a tick it already has: a token
 * alone does not stop an old leader that wakes up before the new one has
 * reached the sink.
 */
export class ReminderSink {
  /** @param {{fencing?: boolean, keepTicks?: number}} [o] keepTicks: ticks remembered (a day of minutes) */
  constructor({ fencing = true, keepTicks = 1440 } = {}) {
    this.fencing = fencing;
    this.keepTicks = keepTicks;
    this.lastToken = 0;
    this.runs = new Map(); // tick -> [instance ids]
    this.total = 0;
    this.rejected = 0;
  }

  /** @returns {boolean} whether the run was accepted */
  run(instance, tick, token) {
    if (this.fencing && token !== null && token !== undefined) {
      if (token < this.lastToken || this.runs.has(tick)) {
        this.rejected++;
        return false;
      }
      this.lastToken = token;
    }
    if (!this.runs.has(tick)) {
      this.runs.set(tick, []);
      if (this.runs.size > this.keepTicks) this.runs.delete(this.runs.keys().next().value);
    }
    this.runs.get(tick).push(instance);
    this.total++;
    return true;
  }
}

/**
 * Sliding-window counter: two fixed windows, the previous one weighted by
 * how much of it still overlaps the sliding window. Counts only allowed
 * requests. Pure, so the local and the shared limiter run the same code.
 * @param {{win: number, cur: number, prev: number}|undefined} s
 * @param {number} now
 * @param {number} limit
 * @param {number} windowMs
 * @returns {{state: object, allowed: boolean, estimate: number}}
 */
export function slidingWindow(s, now, limit, windowMs) {
  const win = Math.floor(now / windowMs);
  let st = s ? { ...s } : { win, cur: 0, prev: 0 };
  if (st.win !== win) st = { win, cur: 0, prev: st.win === win - 1 ? st.cur : 0 };
  const frac = (now - win * windowMs) / windowMs;
  const estimate = st.prev * (1 - frac) + st.cur + 1;
  const allowed = estimate <= limit;
  if (allowed) st.cur++;
  return { state: st, allowed, estimate };
}

/**
 * The shared pieces every instance talks to.
 * @param {object} o
 * @param {{now(): number, after(ms: number, fn: () => void): object, cancel(h: object): void}} o.clock
 * @param {import('./store.js').KVStore} o.store
 * @param {import('./store.js').ObjectStore} o.objects
 * @param {import('./tokens.js').Keyring} o.keyring
 * @param {() => string} o.newId random ids (sessions, token ids, files)
 * @param {ReminderSink} [o.sink]
 * @param {(order: {id: string, user: string, items: string[]}) => void} [o.onOrder] gets every paid
 *   order (know it by its id: after a failover of the store the same one can come again)
 * @param {number} [o.sessionTtlMs] store sessions and token lifetime
 * @param {number} [o.cartTtlMs]
 * @param {number} [o.paymentMs] what a checkout waits for the payment call
 * @param {number} [o.leaseMs] leader lease
 * @param {number} [o.configTtlMs] how long an instance caches `config:shop`
 */
export function createShared({ clock, store, objects, keyring, newId, sink = new ReminderSink(), onOrder = () => {}, sessionTtlMs = 15 * 60_000, cartTtlMs = 7 * 24 * 3_600_000, paymentMs = 0, leaseMs = 90_000, configTtlMs = 5_000 }) {
  return { clock, store, objects, keyring, newId, sink, onOrder, sessionTtlMs, cartTtlMs, paymentMs, leaseMs, configTtlMs };
}

const res = (status, body, extra = {}) => ({ status, body, ...extra });

/** Token ids an instance or the store must still refuse (`deny:list`). */
const DENY_LIST = 'deny:list';
/** Prices an instance caches at most; expired entries go once a minute. */
const MAX_CACHED_PRICES = 10_000;
const SWEEP_MS = 60_000;

/**
 * What the shopper sees: the items of a checkout that is waiting for its
 * payment are still in the cart until the payment has come back.
 * @param {{items: string[], order: {id: string, items: string[]}|null}|undefined} cart
 */
export const cartItems = (cart) => (cart ? [...new Set([...(cart.order?.items ?? []), ...cart.items])] : []);

/** One process of the shop. */
export class ShopInstance {
  /**
   * @param {string} id
   * @param {ReturnType<typeof createShared>} shared
   * @param {typeof STATEFUL} [options]
   */
  constructor(id, shared, options = STATELESS) {
    this.id = id;
    this.shared = shared;
    this.o = { ...STATELESS, ...options };
    this.local = {
      sessions: new Map(), carts: new Map(), rl: new Map(), files: new Map(),
      conns: new Map(), cache: new Map(), denied: new Map(),
    };
    this.cfg = null;
    this.cfgReadAt = -Infinity;
    this.unsubs = [];
    this.up = false;
    this.leads = false;
    this.sweptAt = shared.clock.now();
    this.counts = {
      requests: 0, unauthorized: 0, rateLimited: 0, storeErrors: 0, notFound: 0, publishFailed: 0,
      sessions: { hit: 0, miss: 0, revoked: 0, invalid: 0 }, delivered: 0, cronRuns: 0, staleConfig: 0, rateLimitFailOpen: 0,
    };
    this.connSeq = 0;
    /** Added to a deny-list entry's lifetime (0 brings back the skew bug). */
    this.denySkewSec = SKEW_SEC;
  }

  /** Starts the process: reads config (baked mode), subscribes to channels. */
  start() {
    if (this.up) return this;
    this.up = true;
    const { store } = this.shared;
    this.cfg = { ...DEFAULT_CONFIG, ...(store.view(newCtx()).get('config:shop')?.value ?? {}) };
    this.cfgReadAt = this.shared.clock.now();
    if (this.o.fanout === 'pubsub') this.unsubs.push(store.subscribe('cart-events', (m) => this.#deliver(m)));
    if (this.o.cache === 'invalidate') this.unsubs.push(store.subscribe('invalidate', (sku) => this.local.cache.delete(sku)));
    if (this.o.sessions === 'token' && this.o.denyList === 'pushed') {
      this.unsubs.push(store.subscribe('deny', (e) => this.#deny(e)));
      // Pub/sub only reaches instances that are running. This one reads the
      // logouts it missed, after it subscribed: a logout writes the list
      // before it publishes, so each one is in the list or still to come.
      for (const e of store.view(newCtx()).get(DENY_LIST)?.value ?? []) this.#deny(e);
    }
    return this;
  }

  #deny({ jti, exp }) {
    this.local.denied.set(jti, exp);
    this.#sweep();
  }

  /** Forgets denied tokens that have expired and prices past their TTL. */
  #sweep() {
    const now = this.shared.clock.now();
    if (now - this.sweptAt < SWEEP_MS) return;
    this.sweptAt = now;
    for (const [jti, exp] of this.local.denied) if ((exp + this.denySkewSec) * 1000 <= now) this.local.denied.delete(jti);
    for (const [sku, p] of this.local.cache) if (now - p.at >= this.cfg.cacheTtlMs) this.local.cache.delete(sku);
  }

  /**
   * Hands the cron lease back on a graceful stop, so another instance runs
   * the next tick. A killed instance cannot do this: then its lease has to
   * run out first, and a tick can be missed.
   */
  releaseLease() {
    if (!this.leads) return;
    this.leads = false;
    try {
      this.shared.store.view(newCtx()).update(LEASE, (l) => (l?.holder === this.id ? { ...l, until: 0 } : l));
    } catch (err) {
      if (!(err instanceof StoreUnavailable)) throw err; // it runs out by itself
    }
  }

  /**
   * Stops the process. Everything in `local` is gone: that is the point
   * of the lesson. Open connections are dropped (clients reconnect).
   * @returns {{sessions: number, carts: number, files: number, connections: number}} what was lost
   */
  stop() {
    const lost = { sessions: this.local.sessions.size, carts: this.local.carts.size, files: this.local.files.size, connections: 0 };
    for (const set of this.local.conns.values()) lost.connections += set.size;
    for (const u of this.unsubs) u();
    this.unsubs = [];
    for (const k of Object.keys(this.local)) this.local[k] = new Map();
    this.up = false;
    return lost;
  }

  // ---- pieces ---------------------------------------------------------------
  #config(db) {
    const now = this.shared.clock.now();
    if (this.o.config === 'baked') return this.cfg;
    if (this.o.config === 'external-nocache' || now - this.cfgReadAt >= this.shared.configTtlMs) {
      try {
        this.cfg = { ...DEFAULT_CONFIG, ...(db.get('config:shop')?.value ?? {}) };
        this.cfgReadAt = now;
      } catch (err) {
        if (!(err instanceof StoreUnavailable)) throw err;
        this.counts.staleConfig++; // stale-if-error: keep the last good config
      }
    }
    return this.cfg;
  }

  #rateLimit(db, ip, cfg) {
    const now = this.shared.clock.now();
    if (this.o.rateLimit === 'local') {
      const r = slidingWindow(this.local.rl.get(ip), now, cfg.rateLimit, cfg.windowMs);
      this.local.rl.set(ip, r.state);
      return r.allowed;
    }
    // Shared: the same algorithm, run atomically next to the data (one
    // round trip, like a Lua script in Redis). If the store is down the
    // limiter fails open: an outage of the limiter must not become an
    // outage of the shop (the edge still has its own coarse limit).
    let allowed = false;
    try {
      db.update(`rl:${ip}`, (s) => {
        const r = slidingWindow(s, now, cfg.rateLimit, cfg.windowMs);
        allowed = r.allowed;
        return r.state;
      }, { ttlMs: 2 * cfg.windowMs });
    } catch (err) {
      if (!(err instanceof StoreUnavailable)) throw err;
      this.counts.rateLimitFailOpen++;
      return true;
    }
    return allowed;
  }

  #auth(db, req) {
    const s = req.session;
    const c = this.counts.sessions;
    if (typeof s !== 'string' || s.length === 0) {
      c.invalid++;
      return null;
    }
    if (this.o.sessions === 'memory') {
      const rec = this.local.sessions.get(s);
      if (!rec) c.miss++;
      else c.hit++;
      return rec ? { user: rec.user, sid: s } : null;
    }
    if (this.o.sessions === 'store') {
      if (s.length > 64) {
        c.invalid++;
        return null;
      }
      const rec = db.get(`sess:${s}`);
      if (!rec) c.miss++;
      else c.hit++;
      return rec ? { user: rec.value.user, sid: s } : null;
    }
    const now = this.shared.clock.now();
    const v = verifyToken(s, this.shared.keyring, now);
    if (!v.ok) {
      c.invalid++;
      return null;
    }
    const { jti, sub, exp } = v.claims;
    let revoked = false;
    if (this.o.denyList === 'store') revoked = Boolean(db.get(`deny:${jti}`));
    else if (this.o.denyList === 'pushed') revoked = ((this.local.denied.get(jti) ?? -Infinity) + this.denySkewSec) * 1000 > now;
    if (revoked) {
      c.revoked++;
      return null;
    }
    c.hit++;
    return { user: sub, jti, exp };
  }

  #cartKey(user) {
    return `cart:${user}`;
  }

  #readCart(db, user, req) {
    if (this.o.cart === 'memory') return { items: [...(this.local.carts.get(user) ?? [])], from: 'memory' };
    const mode = this.o.cartReads;
    const opts = mode === 'replica' ? { replica: true } : mode === 'replica-ryw' ? { replica: true, minVersion: Number(req.cartVersion) || 0 } : {};
    const fromReplica = db.ctx.replicaReads;
    const r = db.get(this.#cartKey(user), opts);
    return { items: cartItems(r?.value), from: db.ctx.replicaReads > fromReplica ? 'replica' : 'primary' };
  }

  #notify(db, user, event) {
    const m = { user, ...event };
    if (this.o.fanout === 'pubsub') this.#publish(db, 'cart-events', m);
    else this.#deliver(m);
  }

  /**
   * Publishes after a write that has already succeeded. If the shard that
   * owns the channel is down, the event is lost (and counted), but the
   * write must not be reported as failed.
   */
  #publish(db, channel, m) {
    try {
      db.publish(channel, m);
    } catch (err) {
      if (!(err instanceof StoreUnavailable)) throw err;
      this.counts.publishFailed++;
    }
  }

  #deliver(m) {
    for (const conn of this.local.conns.get(m.user) ?? []) {
      conn.received.push(m);
      this.counts.delivered++;
    }
  }

  #price(db, sku, cfg) {
    const now = this.shared.clock.now();
    const hit = this.local.cache.get(sku);
    if (hit && now - hit.at < cfg.cacheTtlMs) return { price: hit.price, cached: true };
    const row = db.get(`product:${sku}`);
    const price = row ? row.value.price : basePrice(sku);
    this.#sweep();
    if (this.local.cache.size >= MAX_CACHED_PRICES) this.local.cache.delete(this.local.cache.keys().next().value);
    this.local.cache.set(sku, { price, at: now });
    return { price, cached: false };
  }

  /**
   * A client connection (a WebSocket in production) to this instance.
   * @param {string} user
   * @returns {{id: string, user: string, instance: string, received: object[]}}
   */
  connect(user) {
    const conn = { id: `${this.id}-c${++this.connSeq}`, user, instance: this.id, received: [] };
    if (!this.local.conns.has(user)) this.local.conns.set(user, new Set());
    this.local.conns.get(user).add(conn);
    return conn;
  }

  /**
   * The reminder cron, phase 1: may this instance run tick `tick`?
   * @returns {{run: boolean, token: number|null}}
   */
  cronCheck(tick, ctx = newCtx()) {
    const db = this.shared.store.view(ctx);
    if (this.o.jobs === 'every') return { run: true, token: null };
    if (this.o.jobs === 'once') return { run: db.setNX(`job:reminders:${tick}`, this.id, { ttlMs: 24 * 3_600_000 }), token: null };
    // Take, renew or respect the lease in one atomic step on one key (a Lua
    // script in Redis): the holder and its token can never disagree.
    const now = this.shared.clock.now();
    let lease = null;
    db.update(LEASE, (cur) => {
      if (cur && cur.until > now && cur.holder !== this.id) lease = cur;
      else {
        const renew = cur?.holder === this.id && cur.until > now;
        lease = { holder: this.id, token: (cur?.token ?? 0) + (renew ? 0 : 1), until: now + this.shared.leaseMs };
      }
      return lease;
    });
    this.leads = lease.holder === this.id;
    return this.leads ? { run: true, token: lease.token } : { run: false, token: null };
  }

  /** Phase 2: run it (the sink checks the fencing token). */
  cronRun(tick, decision) {
    if (!decision.run) return false;
    const ok = this.shared.sink.run(this.id, tick, decision.token);
    if (ok) this.counts.cronRuns++;
    return ok;
  }

  /** Both phases at once (the normal case). With the store down nobody leads, so nobody runs. */
  cronTick(tick) {
    try {
      return this.cronRun(tick, this.cronCheck(tick));
    } catch (err) {
      if (!(err instanceof StoreUnavailable)) throw err;
      return false;
    }
  }

  // ---- requests -------------------------------------------------------------
  /**
   * @param {{method: string, path: string, session?: string|null, ip?: string, body?: object, cartVersion?: number, admin?: boolean}} req
   * @returns {{status: number, body: object, session?: string, cartVersion?: number, waitMs: number, complete?: () => object, ctx: object, instance: string}}
   *   with `complete`, the answer to send is what it returns after `waitMs`
   */
  handle(req) {
    const ctx = newCtx();
    const out = this.#answer(ctx, () => this.#route(req, this.shared.store.view(ctx), ctx));
    this.counts.requests++;
    if (out.status === 401) this.counts.unauthorized++;
    if (out.status === 429) this.counts.rateLimited++;
    if (out.status === 404) this.counts.notFound++;
    return out;
  }

  #answer(ctx, fn) {
    let out;
    try {
      out = fn();
    } catch (err) {
      if (!(err instanceof StoreUnavailable)) throw err;
      this.counts.storeErrors++;
      out = res(503, { error: 'session store unavailable' });
    }
    return { waitMs: 0, ...out, ctx, instance: this.id };
  }

  #route(req, db, ctx) {
    const { method, path } = req;
    const body = req.body ?? {};
    const cfg = this.#config(db);
    if (!this.#rateLimit(db, req.ip ?? 'unknown', cfg)) return res(429, { error: 'rate limited', limit: cfg.rateLimit, windowMs: cfg.windowMs });

    if (method === 'GET' && path.startsWith('/products/')) {
      const sku = path.slice('/products/'.length);
      if (!SKU.test(sku)) return res(400, { error: 'sku like sku-12' });
      return res(200, { sku, ...this.#price(db, sku, cfg) });
    }
    if (method === 'PUT' && path.startsWith('/products/')) {
      const sku = path.slice('/products/'.length);
      if (!req.admin) return res(403, { error: 'admin only' });
      if (!SKU.test(sku) || !Number.isInteger(body.price) || body.price < 1) return res(400, { error: 'sku and an integer price' });
      db.set(`product:${sku}`, { price: body.price });
      this.local.cache.delete(sku);
      if (this.o.cache === 'invalidate') this.#publish(db, 'invalidate', sku);
      return res(200, { sku, price: body.price });
    }
    if (method === 'POST' && path === '/login') {
      if (typeof body.user !== 'string' || !USER.test(body.user)) return res(400, { error: 'user: lowercase letters, digits, dashes' });
      return this.#login(db, body.user);
    }

    const who = this.#auth(db, req);
    if (!who) return res(401, { error: 'not logged in' });

    if (method === 'GET' && path === '/whoami') return res(200, { user: who.user, instance: this.id, configVersion: cfg.version });
    if (method === 'POST' && path === '/logout') return this.#logout(db, who);
    if (method === 'GET' && path === '/cart') {
      const c = this.#readCart(db, who.user, req);
      return res(200, { user: who.user, items: c.items, from: c.from });
    }
    if (method === 'POST' && path === '/cart/items') {
      if (typeof body.sku !== 'string' || !SKU.test(body.sku)) return res(400, { error: 'sku like sku-12' });
      let version = 0;
      let count;
      if (this.o.cart === 'memory') {
        const set = this.local.carts.get(who.user) ?? new Set();
        set.add(body.sku);
        this.local.carts.set(who.user, set);
        count = set.size;
      } else {
        version = db.update(this.#cartKey(who.user), (cur) => {
          const items = [...(cur?.items ?? [])];
          if (!items.includes(body.sku)) items.push(body.sku);
          const next = { items, order: cur?.order ?? null };
          count = cartItems(next).length;
          return next;
        }, { ttlMs: this.shared.cartTtlMs });
      }
      this.#notify(db, who.user, { type: 'cart', sku: body.sku, items: count });
      return res(200, { items: count, cartVersion: version }, { cartVersion: version });
    }
    if (method === 'POST' && path === '/checkout') return this.#checkout(db, ctx, who.user);
    if (method === 'POST' && path === '/uploads') {
      const name = typeof body.name === 'string' ? body.name.slice(0, 100) : 'file';
      const content = typeof body.content === 'string' ? body.content : '';
      if (content.length > 64 * 1024) return res(413, { error: 'at most 64 KB in this demo' });
      const id = this.shared.newId();
      const file = { id, name, content, owner: who.user };
      if (this.o.uploads === 'disk') this.local.files.set(id, file);
      else this.shared.objects.put(ctx, `uploads/${id}`, file);
      return res(201, { id, name, size: content.length });
    }
    if (method === 'GET' && path.startsWith('/uploads/')) {
      const id = path.slice('/uploads/'.length);
      if (!FILE_ID.test(id)) return res(400, { error: 'bad file id' });
      const f = this.o.uploads === 'disk' ? this.local.files.get(id) : this.shared.objects.get(ctx, `uploads/${id}`);
      if (!f || f.owner !== who.user) return res(404, { error: 'no such file' });
      return res(200, { id: f.id, name: f.name, content: f.content });
    }
    return res(404, { error: 'no such route' });
  }

  /**
   * Checkout in two halves around the payment call. The first one turns the
   * items of the cart into an order with an id, in one atomic step, and
   * keeps it under the cart's key. The second one, after the payment, takes
   * it away. If the instance dies in between nothing is lost: the shopper
   * still sees the items, and the next checkout finds the unpaid order and
   * finishes that one. It has the same id, and the id is what a payment
   * provider takes as the idempotency key, so a retry cannot charge twice.
   */
  #checkout(db, ctx, user) {
    const { newId, onOrder, paymentMs, cartTtlMs } = this.shared;
    const key = this.#cartKey(user);
    let order = null;
    if (this.o.cart === 'memory') {
      const items = this.local.carts.get(user);
      if (items) order = { id: newId(), items: [...items] };
      this.local.carts.delete(user);
    } else {
      db.update(key, (cur) => {
        if (!cur) return undefined;
        order = cur.order ?? { id: newId(), items: cur.items };
        return cur.order ? cur : { items: [], order };
      }, { ttlMs: cartTtlMs });
    }
    if (!order) return res(409, { error: 'cart is empty' });

    const complete = () => {
      let version = 0;
      let first = this.o.cart === 'memory';
      if (!first) {
        version = db.update(key, (cur) => {
          first = cur?.order?.id === order.id; // else another try of this checkout has finished it
          if (!first) return cur;
          return cur.items.length > 0 ? { items: cur.items, order: null } : undefined;
        });
      }
      if (first) onOrder({ id: order.id, user, items: order.items });
      return res(200, { ordered: order.items, order: order.id }, { cartVersion: version });
    };
    if (paymentMs <= 0) return complete();
    return res(200, { ordered: order.items, order: order.id }, { waitMs: paymentMs, complete: () => this.#answer(ctx, complete) });
  }

  #login(db, user) {
    const { clock, newId, sessionTtlMs, keyring } = this.shared;
    const now = clock.now();
    if (this.o.sessions === 'memory') {
      const sid = newId();
      this.local.sessions.set(sid, { user, at: now });
      return res(200, { user, instance: this.id }, { session: sid });
    }
    if (this.o.sessions === 'store') {
      const sid = newId();
      db.set(`sess:${sid}`, { user, at: now }, { ttlMs: sessionTtlMs });
      return res(200, { user, instance: this.id }, { session: sid });
    }
    const claims = sessionClaims({ user, jti: newId(), iatSec: Math.floor(now / 1000), lifetimeSec: Math.floor(sessionTtlMs / 1000) });
    const token = signToken(claims, keyring);
    return res(200, { user, instance: this.id }, { session: token });
  }

  #logout(db, who) {
    const now = this.shared.clock.now();
    if (this.o.sessions === 'memory') this.local.sessions.delete(who.sid);
    else if (this.o.sessions === 'store') db.del(`sess:${who.sid}`);
    else if (this.o.denyList !== 'none') {
      // Keep the token id until the token would be rejected anyway: its
      // expiry plus the clock skew the verifier allows.
      const ttlMs = Math.max(1, (who.exp + this.denySkewSec) * 1000 - now);
      if (this.o.denyList === 'store') db.set(`deny:${who.jti}`, 1, { ttlMs });
      else {
        // The list is for the instances that start later, the message for
        // the ones that run now. If either fails the answer is a 503: the
        // token still works somewhere, so the client must try again.
        const entry = { jti: who.jti, exp: who.exp };
        db.update(DENY_LIST, (cur) => [...(cur ?? []).filter((e) => e.jti !== who.jti && (e.exp + this.denySkewSec) * 1000 > now), entry],
          { ttlMs: this.shared.sessionTtlMs + this.denySkewSec * 1000 });
        db.publish('deny', entry);
        this.#deny(entry);
      }
    }
    return res(200, { loggedOut: true, revoked: this.o.sessions !== 'token' || this.o.denyList !== 'none' });
  }
}

/**
 * Random ids from a seeded generator (the simulation) or crypto (HTTP).
 * @param {() => number} rand
 * @returns {() => string} 22 base64url characters (128 bits)
 */
export function idsFrom(rand) {
  const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
  return () => {
    let s = '';
    for (let i = 0; i < 22; i++) s += A[Math.floor(rand() * 64)];
    return s;
  };
}
