/**
 * At-least-once delivery means a handler must be idempotent. This module
 * has the pieces of the classic serverless double-charge bug and its fix:
 *
 * - `PaymentProvider`: a card processor that charges every call, unless the
 *   call carries an idempotency key it has seen before (the way payment
 *   APIs such as Stripe's accept an `Idempotency-Key`), in which case it
 *   returns the first charge again.
 * - `IdempotencyStore`: a key-value table with a strongly consistent
 *   conditional write (the "put if absent" that DynamoDB, Redis SET NX or a
 *   SQL unique key give). `begin` claims a key with an IN_PROGRESS record
 *   and a lease; `complete` stores the result; a later delivery of the
 *   same key gets the stored result. It also offers an eventually
 *   consistent read and an unconditional write, to show the anomaly they
 *   allow (two concurrent deliveries both read "absent" and both charge).
 * - `chargeOne`: the handler logic in four modes:
 *     naive        charge on every delivery;
 *     store        claim the order id in the store first (fixes duplicates
 *                  that arrive after the first finished, and concurrent ones);
 *     store+key    the store and the order id as the provider's idempotency
 *                  key (also fixes the delivery that timed out after
 *                  charging: its record stayed IN_PROGRESS, the lease ran
 *                  out, the retry charged again; with the key the provider
 *                  returns the first charge);
 *     eventual     check-then-act on an eventually consistent read.
 * @module idempotency
 *
 * @author Animesh Kumar Dubey
 */

import { RetryableError } from './platform.js';

/** A card processor that honours idempotency keys. */
export class PaymentProvider {
  constructor() {
    this.charges = [];
    this.byKey = new Map();
    this.byOrder = new Map();
    this.stats = { calls: 0, charges: 0, keyReplays: 0, amountCents: 0 };
  }

  /**
   * @param {{orderId: string, amountCents: number, idempotencyKey?: string}} req
   * @returns {{chargeId: string, orderId: string, amountCents: number, replayed: boolean}}
   */
  charge({ orderId, amountCents, idempotencyKey }) {
    this.stats.calls++;
    if (idempotencyKey && this.byKey.has(idempotencyKey)) {
      this.stats.keyReplays++;
      return { ...this.byKey.get(idempotencyKey), replayed: true };
    }
    const c = { chargeId: `ch_${String(this.charges.length + 1).padStart(6, '0')}`, orderId, amountCents };
    this.charges.push(c);
    this.stats.charges++;
    this.stats.amountCents += amountCents;
    this.byOrder.set(orderId, (this.byOrder.get(orderId) ?? 0) + 1);
    if (idempotencyKey) this.byKey.set(idempotencyKey, c);
    return { ...c, replayed: false };
  }

  /** @param {string} orderId @returns {number} charges made for an order */
  chargesFor(orderId) {
    return this.byOrder.get(orderId) ?? 0;
  }

  /** @returns {{orders: number, doubleCharged: number, extraCharges: number}} */
  summary() {
    let doubleCharged = 0;
    let extra = 0;
    for (const n of this.byOrder.values()) {
      if (n > 1) {
        doubleCharged++;
        extra += n - 1;
      }
    }
    return { orders: this.byOrder.size, doubleCharged, extraCharges: extra };
  }
}

/** An idempotency table. */
export class IdempotencyStore {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {number} [o.leaseMs] how long an IN_PROGRESS claim blocks other deliveries
   * @param {number} [o.ttlMs] how long a COMPLETED result is kept (longer than any redelivery)
   * @param {number} [o.replicaLagMs] staleness of `readEventual`
   */
  constructor({ clock, leaseMs = 10_000, ttlMs = 24 * 3_600_000, replicaLagMs = 0 }) {
    Object.assign(this, { clock, leaseMs, ttlMs, replicaLagMs });
    this.records = new Map();
    this.history = new Map(); // key -> [{at, record}] for the eventually consistent read
    this.stats = { begun: 0, hits: 0, inProgress: 0, leaseTakeovers: 0, completed: 0 };
  }

  #write(key, record) {
    this.records.set(key, record);
    let h = this.history.get(key);
    if (!h) this.history.set(key, (h = []));
    h.push({ at: this.clock.now(), record });
  }

  /**
   * Conditional write: claims `key` if it is absent, or if an earlier claim's
   * lease or a result's TTL has run out.
   * @param {string} key
   * @param {string} owner the request id claiming it
   * @returns {{status: 'started'|'in_progress'|'completed', result?: object}}
   */
  begin(key, owner) {
    const now = this.clock.now();
    const r = this.records.get(key);
    if (r?.status === 'COMPLETED' && now < r.expiresAt) {
      this.stats.hits++;
      return { status: 'completed', result: r.result };
    }
    if (r?.status === 'IN_PROGRESS' && now < r.expiresAt) {
      this.stats.inProgress++;
      return { status: 'in_progress' };
    }
    if (r?.status === 'IN_PROGRESS') this.stats.leaseTakeovers++;
    this.stats.begun++;
    this.#write(key, { status: 'IN_PROGRESS', owner, expiresAt: now + this.leaseMs });
    return { status: 'started' };
  }

  /** Stores the result for `key`. */
  complete(key, owner, result) {
    this.stats.completed++;
    this.#write(key, { status: 'COMPLETED', owner, result, expiresAt: this.clock.now() + this.ttlMs });
  }

  /** Drops a claim after a handled failure, so the retry can start at once. */
  release(key, owner) {
    const r = this.records.get(key);
    if (r?.status === 'IN_PROGRESS' && r.owner === owner) this.records.delete(key);
  }

  /** An eventually consistent read: the record as it was `replicaLagMs` ago. */
  readEventual(key) {
    const h = this.history.get(key);
    if (!h) return null;
    const cut = this.clock.now() - this.replicaLagMs;
    for (let i = h.length - 1; i >= 0; i--) if (h[i].at <= cut) return h[i].record;
    return null;
  }

  /** An unconditional write (no check that the key is still free). */
  put(key, record) {
    this.#write(key, record);
  }
}

/** The charge modes, from the bug to the fix. */
export const CHARGE_MODES = Object.freeze(['naive', 'eventual', 'store', 'store+key']);

/**
 * Charges one order. Runs inside a handler: the provider call is made now
 * and the result is recorded when the handler phase completes (`ctx.defer`),
 * as code after an `await` would. A delivery that times out never records.
 * @param {{orderId: string, amountCents: number}} order
 * @param {object} ctx the handler context
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 * @returns {object} the charge (or the stored one)
 */
export function chargeOne(order, ctx, { store, provider, mode }) {
  const { orderId, amountCents } = order;
  if (typeof orderId !== 'string' || !Number.isInteger(amountCents) || amountCents <= 0) throw new TypeError('order needs orderId and a positive amountCents');
  if (mode === 'naive') return provider.charge({ orderId, amountCents });
  if (mode === 'eventual') {
    const seen = store.readEventual(orderId);
    if (seen?.status === 'COMPLETED') return { ...seen.result, replayed: true };
    const c = provider.charge({ orderId, amountCents });
    ctx.defer(() => store.put(orderId, { status: 'COMPLETED', result: c, expiresAt: Infinity }));
    return c;
  }
  const claim = store.begin(orderId, ctx.requestId);
  if (claim.status === 'completed') return { ...claim.result, replayed: true };
  if (claim.status === 'in_progress') throw new RetryableError(`order ${orderId} is being charged by another delivery`);
  const c = provider.charge({ orderId, amountCents, ...(mode === 'store+key' ? { idempotencyKey: `charge:${orderId}` } : {}) });
  ctx.defer(() => store.complete(orderId, ctx.requestId, c));
  return c;
}

/**
 * A handler for one order (sync or async invocation).
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 */
export const chargeHandler = (deps) => (event, ctx) => chargeOne(event, ctx, deps);

/**
 * A handler for a queue batch: charges each record, and reports the ones
 * that must be retried (in progress elsewhere) as partial batch failures.
 * @param {{store: IdempotencyStore, provider: PaymentProvider, mode: string}} deps
 */
export const chargeBatchHandler = (deps) => (event, ctx) => {
  const batchItemFailures = [];
  const charged = [];
  for (const r of event.Records) {
    try {
      charged.push(chargeOne(r.body, ctx, deps).chargeId);
    } catch (err) {
      if (err instanceof RetryableError) batchItemFailures.push({ itemIdentifier: r.messageId });
      else throw err;
    }
  }
  return { charged, batchItemFailures };
};
