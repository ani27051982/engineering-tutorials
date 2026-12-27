/**
 * Remembers which order each `Idempotency-Key` of POST /orders made, so a
 * client that repeats a request after a lost answer gets the first order
 * back, and not a second order with a second charge. The consumers cannot
 * help here: they dedupe by order id, and a second POST makes a new one.
 *
 * It belongs to the order service's write model: in memory, like the orders,
 * and bounded to the newest `maxKeys` keys, each for `ttlMs`. After a
 * restart, an expiry or an eviction the same key makes a new order. In
 * production it is a table with a unique (customer, key), written in the
 * transaction that writes the order and its outbox row
 * (../../patterns/idempotency-keys has the full version).
 * @module idempotency
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';

/** What a key may look like (the same rule as for a correlation id). */
export const IDEMPOTENCY_KEY = /^[A-Za-z0-9._:-]{1,64}$/;

/** The key was already used for another order (HTTP 422). */
export class KeyReusedError extends Error {
  constructor() {
    super('this Idempotency-Key was used with another body');
    this.status = 422;
  }
}

/**
 * Hashes everything of a valid body that the order is made from. The order
 * of the fields does not matter, and a field the service ignores does not
 * count.
 */
const fingerprintOf = (input) => createHash('sha256').update(JSON.stringify([
  input.restaurantId, input.city, input.items.map((it) => [it.sku, it.qty, it.price]), typeof input.promoCode === 'string' ? input.promoCode : null,
])).digest('base64');

export class IdempotencyKeys {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {number} [o.maxKeys]
   * @param {number} [o.ttlMs] 24 hours by default
   */
  constructor({ clock, maxKeys = 100_000, ttlMs = 86_400_000 }) {
    Object.assign(this, { clock, maxKeys, ttlMs });
    this.used = new Map(); // customer/key -> { fingerprint, at, result }, oldest first
  }

  /** The customer is part of it: two customers may choose the same key. A `/` is in neither. */
  static #id(input, key) {
    return `${input.customerId}/${key}`;
  }

  #expired(entry) {
    return this.clock.now() - entry.at >= this.ttlMs;
  }

  /**
   * What the first request with this key made, or null when there was none.
   * @param {object} input a valid order body
   * @param {string} key
   * @throws {KeyReusedError} when the first request had another body
   */
  find(input, key) {
    const seen = this.used.get(IdempotencyKeys.#id(input, key));
    if (!seen || this.#expired(seen)) return null;
    if (seen.fingerprint !== fingerprintOf(input)) throw new KeyReusedError();
    return seen.result;
  }

  /**
   * Call it only when the order is placed: a failed request must not use up
   * its key, and must not push out the key of an order that exists.
   */
  remember(input, key, result) {
    const id = IdempotencyKeys.#id(input, key);
    this.used.delete(id); // an expired one, so that the new one goes to the end
    this.used.set(id, { fingerprint: fingerprintOf(input), at: this.clock.now(), result });
    for (const [oldest, entry] of this.used) {
      if (this.used.size <= this.maxKeys && !this.#expired(entry)) break;
      this.used.delete(oldest);
    }
  }
}
