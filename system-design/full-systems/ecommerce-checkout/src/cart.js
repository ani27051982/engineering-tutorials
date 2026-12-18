/**
 * The cart service.
 *
 * Carts live in a partitioned key-value store, keyed by owner:
 * `cart:u:{userId}` for a signed-in shopper (partitioned by user id, so a
 * shopper's cart is one record on one partition, read and written by any
 * of their devices) and `cart:g:{guestId}` for a guest (the id is in a
 * cookie). A cart record:
 *
 *   {lines: [{sku, qty, shownCents, priceVersion, addedAt}],
 *    mergedGuests: [guestId...], checkedOut: [checkoutId...], updatedAt}
 *
 * - every change is one atomic update of that record (two devices adding
 *   at the same moment both keep their item); `casWrites: false` is the
 *   lost-update bug (read the cart, write the whole cart back);
 * - each line keeps the price the shopper was **shown** when adding it;
 *   reading the cart reports lines whose price has changed since, and the
 *   checkout re-validates every price (the stale price anomaly);
 * - **merge on login**: the guest cart is folded into the user cart.
 *   Rules for a sku in both: quantities are added, capped at 10 per line
 *   and at the product's per-user limit; the line keeps the most recently
 *   shown price; at most 50 lines (extra guest lines are dropped and
 *   reported). The merge is idempotent: the user cart records the guest
 *   id inside the same atomic update, so a retried or concurrent login
 *   (two tabs) does not add the quantities twice;
 * - **abandonment**: a sweeper emits one `CartAbandoned` event per cart
 *   version that has items and has not changed for `abandonAfterMs` (a
 *   reminder email, a retargeting audience).
 * @module cart
 *
 * Author: Animesh Kumar Dubey
 */

export const MAX_QTY_PER_LINE = 10;
export const MAX_LINES = 50;

/** @param {{userId?: string, guestId?: string}} owner */
export function cartKey(owner) {
  if (owner.userId) return `cart:u:${owner.userId}`;
  if (owner.guestId) return `cart:g:${owner.guestId}`;
  throw new RangeError('a cart needs a user id or a guest id');
}

const emptyCart = () => ({ lines: [], mergedGuests: [], checkedOut: [], updatedAt: 0 });

export class CartService {
  /**
   * @param {object} o
   * @param {import('./store.js').PartitionedStore} o.store
   * @param {import('./catalog.js').Catalog} o.catalog
   * @param {{now(): number}} o.clock
   * @param {(event: object) => void} [o.emit] where CartAbandoned goes
   * @param {boolean} [o.casWrites] atomic updates (false: read, then write the whole cart)
   * @param {boolean} [o.mergeMarker] record merged guest ids (false: a retried merge adds twice)
   * @param {number} [o.abandonAfterMs]
   */
  constructor({ store, catalog, clock, emit = () => {}, casWrites = true, mergeMarker = true, abandonAfterMs = 30 * 60_000 }) {
    Object.assign(this, { store, catalog, clock, emit, casWrites, mergeMarker, abandonAfterMs });
    this.touched = new Map(); // cart key -> {at, version, notified}
    this.stats = { adds: 0, merges: 0, mergeReplays: 0, conflicts: 0, abandoned: 0 };
  }

  #touch(key, at) {
    const t = this.touched.get(key);
    this.touched.set(key, { at, version: (t?.version ?? 0) + 1, notified: false });
  }

  /** Applies `change(cart)` atomically (or read-then-write when casWrites is off). */
  #change(owner, change, cb) {
    const key = cartKey(owner);
    if (!this.casWrites) {
      this.store.get(key, (err, rec) => {
        if (err) return cb(err);
        const cart = rec?.value ?? emptyCart();
        const result = change(cart, this.clock.now());
        cart.updatedAt = this.clock.now();
        this.store.put(key, cart, (e) => {
          if (!e) this.#touch(key, cart.updatedAt);
          cb(e, result);
        });
      });
      return;
    }
    this.store.update(key, (cur, now) => {
      const cart = cur?.value ?? emptyCart();
      const result = change(cart, now);
      if (result?.error) return { result };
      cart.updatedAt = now;
      return { set: cart, result };
    }, (err, result) => {
      if (!err && !result?.error) this.#touch(key, this.clock.now());
      cb(err, result);
    });
  }

  /**
   * Adds `qty` of `sku` (the shown price is captured now).
   * @param {{userId?: string, guestId?: string}} owner
   */
  add(owner, sku, qty, cb) {
    const p = this.catalog.get(sku);
    if (!p) return cb(null, { error: 'UNKNOWN_SKU' });
    if (!Number.isInteger(qty) || qty < 1) return cb(null, { error: 'BAD_QTY' });
    const cap = Math.min(MAX_QTY_PER_LINE, p.limitPerUser ?? Infinity);
    this.stats.adds++;
    this.#change(owner, (cart, now) => {
      const line = cart.lines.find((l) => l.sku === sku);
      if (line) {
        line.qty = Math.min(cap, line.qty + qty);
        line.shownCents = p.priceCents;
        line.priceVersion = p.priceVersion;
      } else {
        if (cart.lines.length >= MAX_LINES) return { error: 'CART_FULL' };
        cart.lines.push({ sku, qty: Math.min(cap, qty), shownCents: p.priceCents, priceVersion: p.priceVersion, addedAt: now });
      }
      return { lines: cart.lines.length, qty: cart.lines.find((l) => l.sku === sku).qty };
    }, cb);
  }

  /** Sets a line's quantity (0 removes it). */
  setQty(owner, sku, qty, cb) {
    if (!Number.isInteger(qty) || qty < 0 || qty > MAX_QTY_PER_LINE) return cb(null, { error: 'BAD_QTY' });
    this.#change(owner, (cart) => {
      const i = cart.lines.findIndex((l) => l.sku === sku);
      if (i < 0) return { error: 'NOT_IN_CART' };
      if (qty === 0) cart.lines.splice(i, 1);
      else cart.lines[i].qty = Math.min(qty, this.catalog.get(sku)?.limitPerUser ?? qty);
      return { lines: cart.lines.length };
    }, cb);
  }

  /**
   * The cart with current prices next to the shown ones.
   * @returns via cb: {lines: [{sku, qty, shownCents, currentCents, priceChanged}], shownSubtotalCents, currentSubtotalCents, priceChanged, version}
   */
  get(owner, cb) {
    this.store.get(cartKey(owner), (err, rec) => {
      if (err) return cb(err);
      cb(null, this.view(rec?.value ?? emptyCart(), rec?.version ?? 0));
    });
  }

  /** Annotates a raw cart with current prices. */
  view(cart, version = 0) {
    const lines = cart.lines.map((l) => {
      const p = this.catalog.get(l.sku);
      return { sku: l.sku, qty: l.qty, shownCents: l.shownCents, currentCents: p.priceCents, priceChanged: p.priceCents !== l.shownCents };
    });
    return {
      lines, version,
      shownSubtotalCents: lines.reduce((t, l) => t + l.qty * l.shownCents, 0),
      currentSubtotalCents: lines.reduce((t, l) => t + l.qty * l.currentCents, 0),
      priceChanged: lines.some((l) => l.priceChanged),
    };
  }

  /**
   * Merges a guest cart into a user cart (login).
   * @returns via cb: {merged: boolean, replay: boolean, conflicts: object[], dropped: string[], lines: number}
   */
  merge(guestId, userId, cb) {
    const gKey = cartKey({ guestId });
    this.store.get(gKey, (err, rec) => {
      if (err) return cb(err);
      const guest = rec?.value;
      if (!guest || guest.lines.length === 0) return cb(null, { merged: false, replay: false, conflicts: [], dropped: [], lines: 0 });
      this.#change({ userId }, (cart) => {
        if (this.mergeMarker && cart.mergedGuests.includes(guestId)) return { merged: false, replay: true, conflicts: [], dropped: [], lines: cart.lines.length };
        const conflicts = [];
        const dropped = [];
        for (const g of guest.lines) {
          const p = this.catalog.get(g.sku);
          const cap = Math.min(MAX_QTY_PER_LINE, p?.limitPerUser ?? Infinity);
          const u = cart.lines.find((l) => l.sku === g.sku);
          if (u) {
            const sum = u.qty + g.qty;
            const qty = Math.min(sum, cap);
            const rule = sum <= cap ? 'added' : cap < MAX_QTY_PER_LINE ? `capped at the purchase limit (${cap})` : `capped at ${MAX_QTY_PER_LINE} per line`;
            conflicts.push({ sku: g.sku, guest: g.qty, user: u.qty, result: qty, rule });
            u.qty = qty;
            if (g.addedAt > u.addedAt) {
              u.shownCents = g.shownCents;
              u.priceVersion = g.priceVersion;
              u.addedAt = g.addedAt;
            }
          } else if (cart.lines.length >= MAX_LINES) {
            dropped.push(g.sku);
          } else {
            cart.lines.push({ ...g, qty: Math.min(g.qty, cap) });
          }
        }
        cart.mergedGuests.push(guestId);
        if (cart.mergedGuests.length > 20) cart.mergedGuests.shift();
        return { merged: true, replay: false, conflicts, dropped, lines: cart.lines.length };
      }, (e, r) => {
        if (e) return cb(e);
        if (r.merged) {
          this.stats.merges++;
          this.stats.conflicts += r.conflicts.length;
        }
        if (r.replay) this.stats.mergeReplays++;
        // The guest cart goes away after the user cart has it (a crash in
        // between is harmless: the next merge is a replay).
        this.store.del(gKey, (e2) => {
          this.touched.delete(gKey);
          cb(e2, r);
        });
      });
    });
  }

  /**
   * Removes the purchased lines after an order (idempotent by checkout id).
   * @param {string} userId @param {string} checkoutId @param {{sku: string, qty: number}[]} lines
   */
  clearPurchased(userId, checkoutId, lines, cb) {
    this.#change({ userId }, (cart) => {
      if (cart.checkedOut.includes(checkoutId)) return { cleared: 0, replay: true };
      let cleared = 0;
      for (const b of lines) {
        const i = cart.lines.findIndex((l) => l.sku === b.sku);
        if (i < 0) continue;
        cart.lines[i].qty -= b.qty;
        cleared++;
        if (cart.lines[i].qty <= 0) cart.lines.splice(i, 1);
      }
      cart.checkedOut.push(checkoutId);
      if (cart.checkedOut.length > 20) cart.checkedOut.shift();
      return { cleared, replay: false };
    }, cb);
  }

  /**
   * Emits CartAbandoned for carts with items, idle for abandonAfterMs, once
   * per cart version.
   * @returns {number} events emitted
   */
  sweepAbandoned() {
    const now = this.clock.now();
    let n = 0;
    for (const [key, t] of this.touched) {
      if (now - t.at < this.abandonAfterMs) continue;
      this.touched.delete(key); // the next change to the cart adds it again
      const cart = this.store.raw(key)?.value;
      if (!cart || cart.lines.length === 0) continue;
      n++;
      this.stats.abandoned++;
      this.emit({ type: 'CartAbandoned', cartKey: key, version: t.version, items: cart.lines.reduce((s, l) => s + l.qty, 0), idleMs: now - t.at });
    }
    return n;
  }
}
