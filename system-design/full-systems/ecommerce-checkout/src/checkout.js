/**
 * The checkout: an orchestrated saga with a saga log, compensations and
 * an idempotency key on every step.
 *
 * Two requests, like a real checkout page:
 *
 *   start (Idempotency-Key)   load_cart, validate (re-price), price
 *                             (shipments, promotions, shipping, tax),
 *                             reserve_stock (soft holds with a TTL)
 *   pay   (the checkout id)   hold_promos (per-user limits), authorize,
 *                             commit_stock (hard), create_order (PIVOT:
 *                             order + OrderCreated in one atomic write),
 *                             commit_promos, clear_cart
 *
 * The saga log is one record per checkout, `chk:{checkoutId}` (that is
 * `chk:{userId}.{idempotencyKey}`) in the checkout store. It is written
 * when the start begins and when it ends, when a pay claims the saga,
 * after the authorization (so a crash can find and void it), after the
 * order and at the end. The steps in between leave no line, so recovery
 * undoes what *may* have happened; every undo is idempotent.
 *
 * Idempotency on every step: the client's key makes the checkout id (a
 * retried start or a double-clicked pay finds the same record: a replay
 * returns the first answer, a concurrent one gets IN_PROGRESS); the
 * stock holds are keyed by checkout id and start attempt, the promotion
 * and purchase-limit holds by checkout id, the authorization by
 * `{checkoutId}:auth@{processor}`, the order id is fixed at start, the
 * capture by shipment id.
 *
 * A start that failed because a store was BUSY, or whose orchestrator
 * died, has given (or gives, by its TTL) its holds back and has told the
 * customer nothing final: the same key starts it again. Every other
 * failure is an answer and is replayed.
 *
 * Failure before the pivot runs the compensations in reverse (return
 * committed stock, void the authorization, release the promotion uses,
 * release the holds). After the pivot the saga only goes forward: the
 * remaining steps are retried until they succeed.
 *
 * A checkout that is started and never paid keeps its holds until the
 * TTL; the inventory returns them and the sweeper marks the saga
 * expired. `recover()` finds sagas stuck in `paying` (the orchestrator
 * died) and finishes them: forward if the order exists, else back.
 *
 * "Died" is a guess made from silence. Whoever takes a saga over raises
 * its `claim` number, and a write to the log counts only with the current
 * number; an order id that was given up is fenced. So an orchestrator
 * that was only slow finds out and undoes its own steps instead of
 * creating an order nobody paid for.
 *
 * Every piece can be switched off (`options`) to show what goes wrong:
 * `idempotency`, `compensate`, `revalidate`, and in the services the
 * inventory mode, the TTL, the outbox and the payment gateway switches.
 * @module checkout
 *
 * Author: Animesh Kumar Dubey
 */

import { addressProblem, SHIPPING } from './catalog.js';
import { Histogram } from './metrics.js';
import { priceOrder } from './pricing.js';
import { PROMOS } from './promotions.js';
import { parallel, untilDone } from './store.js';

export const START_STEPS = ['load_cart', 'validate', 'price', 'reserve_stock'];
export const PAY_STEPS = ['hold_promos', 'authorize', 'commit_stock', 'create_order', 'commit_promos', 'clear_cart'];
export const PIVOT = 'create_order';

/** HTTP status of each error code. */
export const STATUS = {
  BAD_REQUEST: 400, EMPTY_CART: 409, PRICE_CHANGED: 409, OUT_OF_STOCK: 409, PURCHASE_LIMIT: 409, PROMO_LIMIT: 409, IN_PROGRESS: 409,
  IDEMPOTENCY_MISMATCH: 422, NOT_FOUND: 404, CHECKOUT_EXPIRED: 410, DECLINED: 402,
  PAYMENT_UNAVAILABLE: 503, PAYMENT_UNKNOWN: 503, BUSY: 503, SHED: 503, CRASHED: 503,
};

/** A checkout failure with a stable code. */
export class CheckoutError extends Error {
  constructor(code, message, details = {}) {
    super(message ?? code);
    this.code = code;
    this.status = STATUS[code] ?? 500;
    this.details = details;
    /** The checkout is over: sending the same call again only repeats this answer. */
    this.final = false;
  }

  /** A stored failure, as the answer to a repeated call. */
  static replayed(stored) {
    const { error, message, ...details } = stored;
    const e = new CheckoutError(error, message, { ...details, replay: true });
    e.final = true;
    return e;
  }

  toJSON() {
    return { error: this.code, message: this.message, ...this.details };
  }
}

/** An optional field that was sent (null counts as left out; 0, "" and false do not). */
const given = (v) => v !== undefined && v !== null;

const fail = (code, message, details) => new CheckoutError(code, message, details);

/**
 * A copy of a saga record good enough for the log: the nested objects
 * (pricing, holds, auth) are never changed after they are set, so only
 * the top level, ctx and the step list are copied (much cheaper than a
 * deep clone at 200,000 checkouts).
 */
const snapshot = (rec) => ({ ...rec, ctx: { ...rec.ctx }, done: [...rec.done] });
/** Store errors (BUSY) and processor errors become checkout errors with their own code. */
const asCheckoutError = (err) => (err instanceof CheckoutError ? err : fail(STATUS[err?.code] ? err.code : 'BUSY', err?.message));

export class CheckoutService {
  /**
   * @param {object} o
   * @param {object} o.shop the services (see shop.js)
   * @param {object} [o.options]
   * @param {boolean} [o.options.idempotency] honour the client's key and the saga state
   * @param {boolean} [o.options.compensate] undo on failure
   * @param {boolean} [o.options.revalidate] re-price at checkout
   * @param {number} [o.options.reservationTtlMs]
   * @param {(step: string) => boolean} [o.options.crashAfterStep] fault injection
   * @param {number} [o.options.stuckAfterMs] sagas idle this long are taken over (paying: by recover(), starting: by the next call with the key)
   */
  constructor({ shop, options = {} }) {
    this.shop = shop;
    this.o = { idempotency: true, compensate: true, revalidate: true, reservationTtlMs: 15 * 60_000, crashAfterStep: () => false, stuckAfterMs: 30_000, ...options };
    this.steps = new Histogram('checkout_step_duration_seconds', 'Duration of each checkout saga step (and of the whole start and pay requests).', {
      buckets: [0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10], maxSamples: options.maxSamples ?? 20_000,
    });
    this.funnel = { started: 0, validated: 0, reserved: 0, payStarted: 0, authorized: 0, ordered: 0 };
    this.results = {};
    this.compensations = { void_auth: 0, uncommit_stock: 0, release_stock: 0, release_promo: 0 };
    this.stats = { replays: 0, inProgress: 0, expiredSagas: 0, recovered: 0, crashed: 0, staleOrders: 0, staleCents: 0, priceChanged: 0, forwardRetries: 0, cancelled: 0 };
    /** checkoutIds of sagas in `paying` (recover() reads only these, see #track). */
    this.open = new Set();
    /** checkoutIds this orchestrator is working on right now: alive, however long a processor keeps it waiting. */
    this.running = new Set();
    /** [expiresAt, checkoutId] in expiry order (sweepExpired reads only due ones). */
    this.expiryQueue = [];
    this.expiryHead = 0;
    this.queued = new Set();
  }

  get #clock() {
    return this.shop.clock;
  }

  #result(code) {
    this.results[code] = (this.results[code] ?? 0) + 1;
  }

  #observe(step, ms) {
    this.steps.observe({ step }, ms / 1000);
  }

  /** Runs steps one after another, timing each; stops at the first error. */
  #runSteps(names, run, cb, i = 0) {
    if (i >= names.length) return cb(null);
    const name = names[i];
    const t0 = this.#clock.now();
    this[`step_${name}`](run, (err) => {
      this.#observe(name, this.#clock.now() - t0);
      if (err) return cb(err, name);
      run.rec.done.push(name);
      if (this.o.crashAfterStep(name, run)) {
        this.stats.crashed++;
        run.crashed = true;
        this.shop.log.warn('orchestrator crashed', { requestId: run.requestId, checkoutId: run.rec.checkoutId, orderId: run.rec.orderId, step: name });
        return this.#crash(run); // no more steps; the saga log is what was persisted
      }
      this.#runSteps(names, run, cb, i + 1);
    });
  }

  /**
   * The process died: the client's connection is reset (it sees a 503
   * and retries or polls), and nothing else of this run happens.
   * recover() finishes the saga from its log.
   */
  #crash(run) {
    this.running.delete(run.rec.checkoutId);
    run.onCrash?.(fail('CRASHED', 'connection reset: the orchestrator stopped'));
  }

  /**
   * Keeps the open-sagas index: the sweepers read only sagas that can
   * still expire or be stuck, not every checkout ever made (a real store
   * keeps this as an index on state and expires_at).
   */
  #track(checkoutId, state, expiresAt) {
    if (state === 'paying') this.open.add(checkoutId);
    else this.open.delete(checkoutId);
    // The TTL is the same for every saga, so expiry times arrive in order
    // and a plain queue is a time index.
    if (state === 'reserved' && Number.isFinite(expiresAt) && !this.queued.has(checkoutId)) {
      this.queued.add(checkoutId);
      this.expiryQueue.push([expiresAt, checkoutId]);
    }
  }

  /**
   * Writes the saga record. What it records has already happened, so a
   * BUSY store is asked again until the write is in. `cb(owned)`: false
   * when somebody else has taken the saga over; nothing is written then.
   */
  #persist(rec, cb) {
    rec.updatedAt = this.#clock.now();
    // A copy: what is in the log is exactly what was written at this point.
    const copy = snapshot(rec);
    untilDone(this.#clock, (k) => this.shop.stores.checkouts.update(`chk:${rec.checkoutId}`, (cur) => (
      cur && cur.value.claim !== copy.claim ? { result: false } : { set: copy, result: true }), k), (_, owned) => {
      if (owned) this.#track(rec.checkoutId, copy.state, copy.expiresAt);
      cb(owned);
    });
  }

  /** The lines with a purchase limit (none in the naive design, which reserves nothing). */
  #limited(rec) {
    if (this.shop.inventory.mode === 'naive') return [];
    return rec.ctx.lines.map((l) => ({ sku: l.sku, qty: l.qty, limit: this.shop.catalog.get(l.sku).limitPerUser })).filter((l) => l.limit);
  }

  /** Gives back what the user's purchase limits count for this checkout, held or (unless `heldOnly`) bought. Idempotent. */
  #releaseLimits(rec, cb, heldOnly = false) {
    parallel(this.#limited(rec).map((l) => (done) => untilDone(this.#clock, (k) => this.shop.purchaseLedger.release(rec.checkoutId, rec.userId, l, k, heldOnly), done)), () => cb());
  }

  #fingerprint(req) {
    return JSON.stringify([req.address?.region, req.address?.zip, req.shippingOption ?? 'standard', [...(req.promoCodes ?? [])].sort(), req.acceptedTotalCents ?? null]);
  }

  // ---------------------------------------------------------------------------
  // start
  // ---------------------------------------------------------------------------

  /**
   * Starts a checkout: validates, prices and soft-reserves the cart.
   * @param {{userId: string, idempotencyKey?: string, address: {region: string, zip: string}, shippingOption?: string, promoCodes?: string[], acceptedTotalCents?: number, requestId?: string}} req
   * @param {(err: CheckoutError|null, r?: object) => void} cb
   */
  start(req, cb) {
    const t0 = this.#clock.now();
    const done = (err, r) => {
      this.#observe('start', this.#clock.now() - t0);
      this.#result(err ? err.code : 'started');
      cb(err, r);
    };
    const bad = !req.userId ? 'userId required'
      : addressProblem(req.address)
      ?? (given(req.shippingOption) && !(typeof req.shippingOption === 'string' && Object.hasOwn(SHIPPING, req.shippingOption)) ? 'shippingOption must be standard or express' : null)
      ?? (given(req.promoCodes) && (!Array.isArray(req.promoCodes) || req.promoCodes.length > 5 || req.promoCodes.some((c) => typeof c !== 'string' || c.length > 32)) ? 'promoCodes: up to 5 strings' : null)
      ?? (given(req.acceptedTotalCents) && !Number.isSafeInteger(req.acceptedTotalCents) ? 'acceptedTotalCents must be an integer' : null);
    if (bad) return done(fail('BAD_REQUEST', bad));
    const key = this.o.idempotency && req.idempotencyKey ? req.idempotencyKey : this.shop.newId('k');
    const checkoutId = `${req.userId}.${key}`;
    const rec = {
      checkoutId, userId: req.userId, orderId: this.shop.newId('o'), fingerprint: this.#fingerprint(req), state: 'starting',
      req: { address: req.address, shippingOption: req.shippingOption ?? 'standard', promoCodes: req.promoCodes ?? [], acceptedTotalCents: req.acceptedTotalCents ?? null },
      // claim: who owns the saga. holdKey: names this attempt's stock holds.
      claim: 1, ctx: { holdKey: checkoutId }, done: [], createdAt: this.#clock.now(), updatedAt: this.#clock.now(), expiresAt: null, startResponse: null, response: null, error: null, payAttempts: 0,
    };
    this.shop.stores.checkouts.update(`chk:${checkoutId}`, (cur, now) => {
      if (!cur) return { set: snapshot(rec), result: { created: true } };
      const v = cur.value;
      const again = v.state === 'failed' ? v.retryable : v.state === 'starting' && now - v.updatedAt >= this.o.stuckAfterMs;
      if (!again || v.fingerprint !== rec.fingerprint) return { result: { created: false, existing: snapshot(v) } };
      // Start over under the same id. New hold keys, because holds of a
      // dead attempt stay until their TTL and may be for another quantity.
      rec.claim = v.claim + 1;
      rec.orderId = v.orderId;
      rec.ctx.holdKey = `${checkoutId}~${rec.claim}`;
      return { set: snapshot(rec), result: { created: true } };
    }, (err, r) => {
      if (err) return done(asCheckoutError(err));
      if (!r.created) return this.#replayStart(r.existing, rec.fingerprint, done);
      this.funnel.started++;
      const run = { rec, requestId: req.requestId, onCrash: done };
      this.#runSteps(START_STEPS, run, (stepErr, at) => {
        if (stepErr) {
          const e = asCheckoutError(stepErr);
          rec.state = 'failed';
          rec.error = e.toJSON();
          rec.retryable = e.code === 'BUSY';
          this.shop.log.info('checkout start failed', { requestId: req.requestId, checkoutId, step: at, error: e.code });
          return this.#persist(rec, () => done(e));
        }
        rec.state = 'reserved';
        rec.expiresAt = this.#clock.now() + this.o.reservationTtlMs;
        rec.startResponse = this.#startResponse(rec);
        this.#persist(rec, (owned) => {
          if (owned) return done(null, rec.startResponse);
          // So slow that a repeated call has started over: these stock holds are
          // nobody's. (The purchase limit counts the checkout, whatever the attempt.)
          this.shop.inventory.release(rec.ctx.holdKey, rec.ctx.holds, () => done(fail('IN_PROGRESS', 'a repeated request took this checkout over')));
        });
      });
    });
  }

  #replayStart(existing, fingerprint, done) {
    if (existing.fingerprint !== fingerprint) return done(fail('IDEMPOTENCY_MISMATCH', 'this Idempotency-Key was used with a different request'));
    this.stats.replays++;
    if (existing.state === 'starting') {
      this.stats.inProgress++;
      return done(fail('IN_PROGRESS', 'this checkout is still starting'));
    }
    if (existing.state === 'failed' && !existing.startResponse) return done(CheckoutError.replayed(existing.error));
    if (existing.state === 'expired' || existing.state === 'cancelled') return done(fail('CHECKOUT_EXPIRED', `checkout ${existing.state}`));
    done(null, { ...existing.startResponse, state: existing.state, replay: true });
  }

  #startResponse(rec) {
    const p = rec.ctx.pricing;
    return {
      checkoutId: rec.checkoutId, orderId: rec.orderId, state: rec.state, expiresAt: rec.expiresAt,
      totalCents: p.totalCents, subtotalCents: p.subtotalCents, discountCents: p.itemDiscountCents + p.orderDiscountCents + p.shippingDiscountCents,
      shippingCents: p.shippingCents, taxCents: p.taxCents, promoCodes: p.promoCodes, etaDays: p.etaDays,
      shipments: p.shipments.map((s) => ({ wh: s.wh, lines: s.lines, amountCents: s.amountCents, etaDays: s.etaDays })),
      priceChanged: rec.ctx.priceChanged,
    };
  }

  step_load_cart(run, cb) {
    const rec = run.rec;
    this.shop.carts.get({ userId: rec.userId }, (err, view) => {
      if (err) return cb(err);
      if (view.lines.length === 0) return cb(fail('EMPTY_CART', 'the cart is empty'));
      rec.ctx.cartLines = view.lines.map((l) => ({ sku: l.sku, qty: l.qty, shownCents: l.shownCents }));
      cb(null);
    });
  }

  /** Re-prices every line from the catalog (the shown price may be stale). */
  step_validate(run, cb) {
    const ctx = run.rec.ctx;
    let changed = 0;
    let staleCents = 0;
    ctx.lines = ctx.cartLines.map((l) => {
      const cur = this.shop.catalog.get(l.sku).priceCents;
      if (cur !== l.shownCents) {
        changed++;
        staleCents += (cur - l.shownCents) * l.qty;
      }
      return { sku: l.sku, qty: l.qty, unitCents: this.o.revalidate ? cur : l.shownCents };
    });
    ctx.priceChanged = changed > 0;
    ctx.staleCents = this.o.revalidate ? 0 : staleCents;
    this.funnel.validated++;
    // The pricing service call (catalog, promotions) costs a little time.
    this.#clock.after(this.shop.latency.pricingMs(), () => cb(null));
  }

  step_price(run, cb) {
    const { rec } = run;
    const ctx = rec.ctx;
    const plan = this.shop.inventory.plan(ctx.lines, rec.req.address.region);
    if (plan.error) return cb(fail('OUT_OF_STOCK', `not enough ${plan.sku}`, { sku: plan.sku }));
    ctx.pricing = priceOrder({ lines: ctx.lines, region: rec.req.address.region, shipments: plan.shipments, shippingOption: rec.req.shippingOption, codes: rec.req.promoCodes });
    const accepted = rec.req.acceptedTotalCents;
    if (this.o.revalidate && ((ctx.priceChanged && accepted !== ctx.pricing.totalCents) || (accepted !== null && accepted !== ctx.pricing.totalCents))) {
      this.stats.priceChanged++;
      return cb(fail('PRICE_CHANGED', 'prices changed since they were shown; confirm the new total', {
        totalCents: ctx.pricing.totalCents, lines: ctx.lines.map((l) => ({ sku: l.sku, unitCents: l.unitCents })),
      }));
    }
    // The tax service call.
    this.#clock.after(this.shop.latency.taxMs(), () => cb(null));
  }

  step_reserve_stock(run, cb) {
    const { rec } = run;
    const { holdKey, pricing } = rec.ctx;
    // Held only: if this attempt was so slow that a repeated one has taken
    // over and paid, the unit counted for this checkout is bought.
    const giveUp = (err) => this.#releaseLimits(rec, () => cb(err), true);
    const limited = this.#limited(rec);
    parallel(limited.map((l) => (done) => this.shop.purchaseLedger.hold(rec.checkoutId, rec.userId, l, this.o.reservationTtlMs, done)), (limitErr, oks) => {
      if (limitErr) return giveUp(limitErr);
      const over = limited.find((_, i) => !oks[i]);
      if (over) return giveUp(fail('PURCHASE_LIMIT', `${over.limit} of ${over.sku} per customer`, { sku: over.sku, limit: over.limit }));
      this.shop.inventory.reserve(holdKey, pricing.shipments, (err, r) => {
        if (err) return giveUp(err);
        if (!r.ok) return giveUp(fail('OUT_OF_STOCK', `not enough ${r.sku}`, { sku: r.sku }));
        rec.ctx.holds = r.holds;
        this.funnel.reserved++;
        cb(null);
      });
    });
  }

  // ---------------------------------------------------------------------------
  // pay
  // ---------------------------------------------------------------------------

  /**
   * Pays for a started checkout.
   * @param {{checkoutId: string, userId: string, card?: string, requestId?: string}} req
   * @param {(err: CheckoutError|null, r?: object) => void} cb
   */
  pay(req, cb) {
    const t0 = this.#clock.now();
    const done = (err, r) => {
      this.#observe('pay', this.#clock.now() - t0);
      this.#result(err ? err.code : r.replay ? 'replayed' : 'ordered');
      cb(err, r);
    };
    const key = `chk:${req.checkoutId}`;
    const claim = (cur, now) => {
      if (!cur || cur.value.userId !== req.userId) return { result: { error: fail('NOT_FOUND', 'no such checkout') } };
      const v = cur.value;
      if (!this.o.idempotency) {
        // No saga state check: every pay call runs the whole thing.
        return { result: { rec: snapshot(v), fresh: true } };
      }
      if (v.state === 'done') return { result: { replay: v.response } };
      if (v.state === 'failed') return { result: { error: CheckoutError.replayed(v.error) } };
      if (v.state === 'paying') return { result: { error: fail('IN_PROGRESS', 'payment in progress; poll GET /checkout/{id}') } };
      if (v.state !== 'reserved' || now > v.expiresAt) return { result: { error: fail('CHECKOUT_EXPIRED', 'the reservation expired; start again') } };
      v.state = 'paying';
      v.claim++;
      v.payAttempts++;
      v.card = req.card ?? 'ok';
      v.updatedAt = now;
      return { set: v, result: { rec: snapshot(v), fresh: true } };
    };
    this.shop.stores.checkouts.update(key, claim, (err, r) => {
      if (err) return done(asCheckoutError(err));
      if (r.fresh) {
        this.running.add(req.checkoutId);
        this.#track(req.checkoutId, 'paying');
      }
      if (r.replay) {
        this.stats.replays++;
        return done(null, { ...r.replay, replay: true });
      }
      if (r.error) {
        if (r.error.code === 'IN_PROGRESS') this.stats.inProgress++;
        if (r.error.details?.replay) this.stats.replays++;
        return done(r.error);
      }
      const rec = r.rec;
      if (!this.o.idempotency) {
        rec.orderId = this.shop.newId('o');
        rec.card = req.card ?? 'ok';
        rec.done = [];
      }
      this.funnel.payStarted++;
      this.#pay({ rec, requestId: req.requestId, onCrash: done }, (e, answer) => {
        this.running.delete(req.checkoutId);
        done(e, answer);
      });
    });
  }

  #pay(run, done) {
    const { rec } = run;
    this.#runSteps(PAY_STEPS.slice(0, PAY_STEPS.indexOf(PIVOT) + 1), run, (err, at) => {
      if (err) return this.#compensate(run, asCheckoutError(err), at, done);
      this.#forward(run, done);
    });
  }

  /** After the pivot: retry the remaining steps until they succeed. */
  #forward(run, done) {
    const { rec } = run;
    const rest = PAY_STEPS.slice(PAY_STEPS.indexOf(PIVOT) + 1).filter((s) => !rec.done.includes(s));
    this.#runSteps(rest, run, (err) => {
      if (err) {
        this.stats.forwardRetries++;
        return this.#clock.after(200, () => this.#forward(run, done));
      }
      rec.state = 'done';
      rec.response = this.#payResponse(rec);
      this.#persist(rec, () => done(null, rec.response));
    });
  }

  #payResponse(rec) {
    const p = rec.ctx.pricing;
    return {
      checkoutId: rec.checkoutId, orderId: rec.orderId, state: 'confirmed', totalCents: p.totalCents, provider: rec.ctx.auth?.provider,
      shipments: p.shipments.map((s) => ({ wh: s.wh, amountCents: s.amountCents, etaDays: s.etaDays })), promoCodes: p.promoCodes,
    };
  }

  #perUserCodes(rec) {
    return rec.ctx.pricing.promoCodes.filter((c) => PROMOS[c]?.perUser);
  }

  step_hold_promos(run, cb) {
    const { rec } = run;
    const codes = this.#perUserCodes(rec);
    rec.ctx.promoHolds = [];
    const next = (i) => {
      if (i >= codes.length) return cb(null);
      this.shop.promoLedger.hold(codes[i], rec.userId, rec.checkoutId, (err, ok) => {
        if (err) return cb(err);
        if (!ok) return cb(fail('PROMO_LIMIT', `${codes[i]} was already used`, { code: codes[i] }));
        rec.ctx.promoHolds.push(codes[i]);
        next(i + 1);
      });
    };
    next(0);
  }

  step_authorize(run, cb) {
    const { rec } = run;
    this.shop.payments.authorize({ key: `${rec.checkoutId}:auth`, amountCents: rec.ctx.pricing.totalCents, card: rec.card, requestId: run.requestId, checkoutId: rec.checkoutId, orderId: rec.orderId }, (err, auth) => {
      if (err) return cb(fail(err.code, err.message));
      rec.ctx.auth = auth;
      this.funnel.authorized++;
      // Saga log: the authorization is durable before anything else happens.
      this.#persist(rec, (owned) => cb(owned ? null : fail('PAYMENT_UNKNOWN', 'recovery gave this checkout up while the card was being authorized')));
    });
  }

  step_commit_stock(run, cb) {
    const { rec } = run;
    const limited = this.#limited(rec);
    parallel(limited.map((l) => (done) => this.shop.purchaseLedger.commit(rec.checkoutId, rec.userId, l, done)), (limitErr, oks) => {
      if (limitErr) return cb(limitErr);
      const over = limited.find((_, i) => !oks[i]);
      if (over) return cb(fail('PURCHASE_LIMIT', `the reservation expired and another checkout used the limit of ${over.limit} ${over.sku}`, { sku: over.sku, limit: over.limit }));
      this.shop.inventory.commit(rec.ctx.holdKey, rec.ctx.holds, (err, r) => {
        if (err) return cb(err);
        if (!r.ok) return cb(fail('OUT_OF_STOCK', 'the reservation expired and the stock was sold'));
        cb(null);
      });
    });
  }

  step_create_order(run, cb) {
    const { rec } = run;
    const p = rec.ctx.pricing;
    const order = {
      orderId: rec.orderId, userId: rec.userId, checkoutId: rec.checkoutId, requestId: run.requestId, status: 'confirmed', createdAt: this.#clock.now(),
      lines: p.lines, totalCents: p.totalCents, taxCents: p.taxCents, shippingCents: p.shippingCents, promoCodes: p.promoCodes,
      auth: rec.ctx.auth, shipments: p.shipments.map((s) => ({ wh: s.wh, lines: s.lines, amountCents: s.amountCents })), staleCents: rec.ctx.staleCents,
    };
    this.shop.orders.create(order, (err, r) => {
      if (err) return cb(err.code === 'FENCED' ? fail('PAYMENT_UNKNOWN', 'recovery gave this checkout up before the order was created') : err);
      if (!r.replay) {
        this.funnel.ordered++;
        if (rec.ctx.staleCents) {
          this.stats.staleOrders++;
          this.stats.staleCents += rec.ctx.staleCents;
        }
      }
      if (r.crashed) {
        // The process died right after the write: the orchestrator stops.
        this.stats.crashed++;
        run.crashed = true;
        return this.#crash(run);
      }
      this.shop.log.info('order created', { requestId: run.requestId, checkoutId: rec.checkoutId, orderId: rec.orderId, totalCents: p.totalCents, provider: rec.ctx.auth.provider });
      // The order exists: from here nothing may fail the step. If recovery
      // has taken over it goes forward too, and every step left is idempotent.
      this.#persist(rec, () => cb(null));
    });
  }

  step_commit_promos(run, cb) {
    const { rec } = run;
    const codes = rec.ctx.promoHolds ?? [];
    let left = codes.length;
    if (left === 0) return cb(null);
    let first = null;
    for (const c of codes) {
      this.shop.promoLedger.commit(c, rec.userId, rec.checkoutId, (err) => {
        if (err && !first) first = err;
        if (--left === 0) cb(first);
      });
    }
  }

  step_clear_cart(run, cb) {
    const { rec } = run;
    this.shop.carts.clearPurchased(rec.userId, rec.checkoutId, rec.ctx.lines, (err) => cb(err));
  }

  /**
   * Undoes, in reverse order, what the failed checkout did, then records
   * the failure. For recovery (`run.unsure`) the log does not say which
   * steps ran after the last write, so it undoes every one that may have.
   */
  #compensate(run, err, at, done) {
    const { rec, unsure = false } = run;
    const c = rec.ctx;
    this.shop.log.warn('checkout failed, compensating', { requestId: run.requestId, checkoutId: rec.checkoutId, orderId: rec.orderId, step: at, error: err.code, compensate: this.o.compensate });
    const actions = [];
    if (this.o.compensate) {
      const inv = this.shop.inventory;
      const holds = inv.mode === 'naive' ? null : c.holds;
      const committed = rec.done.includes('commit_stock');
      const giveBack = (undo) => (k) => this.#releaseLimits(rec, () => undo(c.holdKey, c.holds, k));
      if (committed || (unsure && holds)) actions.push(['uncommit_stock', giveBack(inv.uncommit.bind(inv))]);
      if (c.auth) actions.push(['void_auth', (k) => this.shop.payments.void(c.auth, k)]);
      else if (unsure) actions.push(['void_auth', (k) => this.shop.payments.voidAll(`${rec.checkoutId}:auth`, k)]);
      for (const code of unsure ? this.#perUserCodes(rec) : c.promoHolds ?? []) actions.push(['release_promo', (k) => this.shop.promoLedger.release(code, rec.userId, rec.checkoutId, k)]);
      if (!committed && holds) actions.push(['release_stock', giveBack(inv.release.bind(inv))]);
    }
    err.final = true;
    const next = (i) => {
      if (i >= actions.length) {
        rec.state = 'failed';
        rec.error = err.toJSON();
        return this.#persist(rec, () => done(err));
      }
      const [name, fn] = actions[i];
      // Compensations are idempotent; retry a failed one until it works.
      // One that found nothing to undo (false) is not counted.
      untilDone(this.#clock, fn, (_, did) => {
        if (did !== false) this.compensations[name]++;
        next(i + 1);
      });
    };
    next(0);
  }

  // ---------------------------------------------------------------------------
  // status, cancel, expiry, recovery
  // ---------------------------------------------------------------------------

  /** The saga record as the client may see it. */
  status(userId, checkoutId, cb) {
    this.shop.stores.checkouts.get(`chk:${checkoutId}`, (err, rec) => {
      if (err) return cb(asCheckoutError(err));
      if (!rec || rec.value.userId !== userId) return cb(fail('NOT_FOUND', 'no such checkout'));
      const v = rec.value;
      cb(null, { checkoutId, orderId: v.orderId, state: v.state, steps: v.done, expiresAt: v.expiresAt, response: v.response, error: v.error });
    });
  }

  /** Cancels a reserved checkout and releases its holds. */
  cancel(userId, checkoutId, cb) {
    this.shop.stores.checkouts.update(`chk:${checkoutId}`, (cur) => {
      if (!cur || cur.value.userId !== userId) return { result: { error: fail('NOT_FOUND', 'no such checkout') } };
      const v = cur.value;
      if (v.state !== 'reserved') return { result: { state: v.state, cancelled: false } };
      v.state = 'cancelled';
      return { set: v, result: { cancelled: true, rec: snapshot(v), state: 'cancelled' } };
    }, (err, r) => {
      if (err) return cb(asCheckoutError(err));
      if (r.error) return cb(r.error);
      if (!r.cancelled) return cb(null, { state: r.state, cancelled: false });
      this.stats.cancelled++;
      this.#track(checkoutId, 'cancelled');
      this.compensations.release_stock++;
      this.#releaseLimits(r.rec, () => this.shop.inventory.release(r.rec.ctx.holdKey, r.rec.ctx.holds, () => cb(null, { state: 'cancelled', cancelled: true })));
    });
  }

  /** Marks reserved sagas past their TTL as expired (their holds expire in the inventory). */
  sweepExpired() {
    const now = this.#clock.now();
    let n = 0;
    const q = this.expiryQueue;
    while (this.expiryHead < q.length && q[this.expiryHead][0] <= now) {
      const id = q[this.expiryHead++][1];
      this.queued.delete(id);
      const v = this.shop.stores.checkouts.raw(`chk:${id}`)?.value;
      if (v?.state === 'reserved' && v.expiresAt <= now) {
        v.state = 'expired';
        n++;
      }
    }
    if (this.expiryHead > 4096 && this.expiryHead * 2 > q.length) {
      q.splice(0, this.expiryHead);
      this.expiryHead = 0;
    }
    this.stats.expiredSagas += n;
    return n;
  }

  /**
   * Finishes sagas whose orchestrator died in `paying`: forward if the
   * order exists (the pivot was passed), else compensate. The takeover is
   * one atomic update of the log, so one recovery works on a saga at a
   * time; a store that answers BUSY leaves it to the next pass.
   * @param {(err: null, n: number) => void} [cb] sagas finished
   */
  recover(cb = () => {}) {
    const { stuckAfterMs } = this.o;
    const log = this.shop.stores.checkouts;
    const stuck = [];
    for (const id of this.open) {
      if (this.running.has(id)) continue;
      const v = log.raw(`chk:${id}`)?.value;
      if (v?.state !== 'paying') this.open.delete(id); // another instance finished it
      else if (this.#clock.now() - v.updatedAt >= stuckAfterMs) stuck.push(id);
    }
    parallel(stuck.map((id) => (done) => {
      this.running.add(id);
      const finished = (n) => {
        this.running.delete(id);
        done(null, n);
      };
      log.update(`chk:${id}`, (cur, now) => {
        const v = cur?.value;
        if (v?.state !== 'paying' || now - v.updatedAt < stuckAfterMs) return { result: null };
        v.claim++;
        v.updatedAt = now;
        return { set: v, result: snapshot(v) };
      }, (err, rec) => (err || !rec ? finished(0) : this.#finish(rec, finished)));
    }), (_, ns) => cb(null, ns.reduce((t, n) => t + n, 0)));
  }

  /** Recovery of one saga that this orchestrator has just claimed. */
  #finish(rec, finished) {
    const run = { rec, requestId: `recover-${rec.checkoutId}`, unsure: true };
    this.shop.orders.getOrFence(rec.orderId, (err, order) => {
      if (err) return finished(0); // unknown is not "no order": ask again on a later pass
      this.stats.recovered++;
      if (order) {
        rec.done = [...new Set([...rec.done, 'hold_promos', 'authorize', 'commit_stock', 'create_order'])];
        rec.ctx.auth = rec.ctx.auth ?? order.auth;
        return this.#forward(run, () => finished(1));
      }
      this.#compensate(run, fail('PAYMENT_UNKNOWN', 'orchestrator crashed before the order was created'), 'recover', () => finished(1));
    });
  }
}
