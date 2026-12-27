/**
 * The promotions engine.
 *
 * Every promotion has a kind (item-level buy-one-get-one, order-level
 * percent or fixed amount, free shipping), a `group` (at most one
 * promotion per group may apply: two order-level discounts do not stack)
 * and optionally `exclusive` (it applies alone), a minimum subtotal, a
 * per-user limit and the flag `auto` (applied without a code).
 *
 * Order of application, fixed and documented because it changes the
 * result: item-level first, then the order-level ones on the subtotal
 * after item discounts (percent before fixed), then shipping. A minimum
 * subtotal is checked against the subtotal after item discounts.
 *
 * The engine evaluates **every valid combination** of the applicable
 * promotions (at most 2^n, n is small: the codes in the cart plus the
 * automatic ones) and picks the largest total discount (ties: fewer
 * promotions, then alphabetical). The greedy alternative (take the
 * biggest one alone first, then add others while the total grows) is
 * kept for the comparison: it can miss the best combination.
 *
 * Per-user limits are enforced with an atomic read-modify-write on the
 * key `promo:{code}:{user}` in the store (`PromoLedger`): a checkout
 * holds a use, the order commits it, a failed checkout releases it. The
 * naive check-then-increment lets two concurrent checkouts both pass.
 * A product's purchase limit ("1 per customer") works the same way
 * (`PurchaseLedger`, key `limit:{sku}:{user}`).
 * @module promotions
 *
 * Author: Animesh Kumar Dubey
 */

export const PROMOS = {
  'SOCKS-BOGO': { kind: 'bogo', sku: 'sku-socks', group: 'item', auto: true, label: 'Socks: buy one, get one free' },
  SAVE10: { kind: 'percent', pct: 10, group: 'order', label: '10% off the order' },
  TAKE15: { kind: 'fixed', cents: 1500, minSubtotalCents: 10_000, group: 'order', label: '$15 off orders of $100 or more' },
  FREESHIP: { kind: 'shipping', group: 'shipping', label: 'Free standard shipping' },
  WELCOME5: { kind: 'fixed', cents: 500, group: 'welcome', perUser: 1, label: '$5 off, once per customer' },
  VIP20: { kind: 'percent', pct: 20, exclusive: true, minSubtotalCents: 20_000, group: 'vip', label: '20% off orders of $200 or more, not combinable' },
};

/**
 * Applies one combination of promotions.
 * @param {string[]} codes
 * @param {{lines: {sku: string, qty: number, unitCents: number}[], shippingCents: number, shippingOption?: string}} ctx
 * @param {Record<string, object>} [promos]
 * @returns {{valid: boolean, reason?: string, itemDiscountCents: number, orderDiscountCents: number, shippingDiscountCents: number, totalDiscountCents: number, lineDiscounts: number[]}}
 */
export function evaluate(codes, ctx, promos = PROMOS) {
  const ps = codes.map((c) => ({ code: c, ...promos[c] }));
  const none = { itemDiscountCents: 0, orderDiscountCents: 0, shippingDiscountCents: 0, totalDiscountCents: 0, lineDiscounts: ctx.lines.map(() => 0) };
  if (ps.some((p) => !p.kind)) return { valid: false, reason: 'unknown code', ...none };
  const groups = new Set();
  for (const p of ps) {
    if (groups.has(p.group)) return { valid: false, reason: `two promotions in group ${p.group}`, ...none };
    groups.add(p.group);
  }
  if (ps.length > 1 && ps.some((p) => p.exclusive)) return { valid: false, reason: 'an exclusive promotion cannot be combined', ...none };

  const lineDiscounts = ctx.lines.map(() => 0);
  for (const p of ps.filter((x) => x.kind === 'bogo')) {
    ctx.lines.forEach((l, i) => {
      if (l.sku === p.sku) lineDiscounts[i] += Math.floor(l.qty / 2) * l.unitCents;
    });
  }
  const gross = ctx.lines.reduce((t, l) => t + l.qty * l.unitCents, 0);
  const itemDiscountCents = lineDiscounts.reduce((t, x) => t + x, 0);
  const qualifying = gross - itemDiscountCents;
  let left = qualifying;
  let orderDiscountCents = 0;
  const order = ps.filter((x) => x.kind === 'percent' || x.kind === 'fixed').sort((a, b) => (a.kind === b.kind ? 0 : a.kind === 'percent' ? -1 : 1));
  for (const p of order) {
    if (p.minSubtotalCents && qualifying < p.minSubtotalCents) return { valid: false, reason: `${p.code} needs a subtotal of ${p.minSubtotalCents} cents`, ...none };
    const d = p.kind === 'percent' ? Math.floor((left * p.pct) / 100) : Math.min(p.cents, left);
    orderDiscountCents += d;
    left -= d;
  }
  let shippingDiscountCents = 0;
  if (ps.some((p) => p.kind === 'shipping')) {
    if ((ctx.shippingOption ?? 'standard') !== 'standard') return { valid: false, reason: 'free shipping is for standard shipping', ...none };
    shippingDiscountCents = ctx.shippingCents;
  }
  return {
    valid: true, itemDiscountCents, orderDiscountCents, shippingDiscountCents,
    totalDiscountCents: itemDiscountCents + orderDiscountCents + shippingDiscountCents, lineDiscounts,
  };
}

/** The codes that apply to this request: what the shopper entered plus the automatic ones. */
export function candidates(entered, promos = PROMOS) {
  const set = new Set((entered ?? []).filter((c) => Object.hasOwn(promos, c)));
  for (const [c, p] of Object.entries(promos)) if (p.auto) set.add(c);
  return [...set].sort();
}

/**
 * The best valid combination of `codes` (exhaustive search).
 * @returns {{codes: string[], considered: number, valid: number} & ReturnType<typeof evaluate>}
 */
export function bestCombination(codes, ctx, promos = PROMOS) {
  const n = codes.length;
  if (n > 12) throw new RangeError('too many promotion codes');
  let best = { codes: [], ...evaluate([], ctx, promos) };
  let valid = 0;
  for (let mask = 1; mask < 1 << n; mask++) {
    const combo = codes.filter((_, i) => mask & (1 << i));
    const r = evaluate(combo, ctx, promos);
    if (!r.valid) continue;
    valid++;
    const better = r.totalDiscountCents > best.totalDiscountCents
      || (r.totalDiscountCents === best.totalDiscountCents && combo.length < best.codes.length)
      || (r.totalDiscountCents === best.totalDiscountCents && combo.length === best.codes.length && combo.join() < best.codes.join());
    if (better) best = { codes: combo, ...r };
  }
  return { ...best, considered: (1 << n) - 1, valid };
}

/**
 * Greedy: sort by value alone, add each one if the combination stays
 * valid and the total discount grows.
 */
export function greedyCombination(codes, ctx, promos = PROMOS) {
  const alone = codes.map((c) => ({ c, v: evaluate([c], ctx, promos) })).filter((x) => x.v.valid).sort((a, b) => b.v.totalDiscountCents - a.v.totalDiscountCents || (a.c < b.c ? -1 : 1));
  let chosen = [];
  let cur = evaluate([], ctx, promos);
  for (const { c } of alone) {
    const r = evaluate([...chosen, c], ctx, promos);
    if (r.valid && r.totalDiscountCents > cur.totalDiscountCents) {
      chosen = [...chosen, c];
      cur = r;
    }
  }
  return { codes: chosen, ...cur };
}

/** Per-user promotion limits, held, committed and released atomically. */
export class PromoLedger {
  /**
   * @param {object} o
   * @param {import('./store.js').PartitionedStore} o.store
   * @param {Record<string, object>} [o.promos]
   * @param {boolean} [o.atomic] false: check, then increment in a second operation (the bug)
   */
  constructor({ store, promos = PROMOS, atomic = true }) {
    Object.assign(this, { store, promos, atomic });
  }

  static key(code, userId) {
    return `promo:${code}:${userId}`;
  }

  /**
   * Holds one use of `code` for `checkoutId`, if the user is under the
   * limit. Idempotent: the same checkout holds once.
   * @param {string} code @param {string} userId @param {string} checkoutId
   * @param {(err: Error|null, ok?: boolean) => void} cb ok false: limit reached
   */
  hold(code, userId, checkoutId, cb) {
    const limit = this.promos[code]?.perUser;
    if (!limit) {
      cb(null, true);
      return;
    }
    const key = PromoLedger.key(code, userId);
    if (!this.atomic) {
      this.store.get(key, (err, rec) => {
        if (err) return cb(err);
        const v = rec?.value ?? { used: 0, holds: {} };
        if (v.holds[checkoutId]) return cb(null, true);
        if (v.used + Object.keys(v.holds).length >= limit) return cb(null, false);
        // The decision was made on a read that may already be stale.
        this.store.update(key, (cur) => {
          const now = cur?.value ?? { used: 0, holds: {} };
          now.holds[checkoutId] = true;
          return { set: now, result: true };
        }, cb);
      });
      return;
    }
    this.store.update(key, (cur) => {
      const v = cur?.value ?? { used: 0, holds: {} };
      if (v.holds[checkoutId]) return { result: true };
      if (v.used + Object.keys(v.holds).length >= limit) return { result: false };
      v.holds[checkoutId] = true;
      return { set: v, result: true };
    }, cb);
  }

  /** Turns the hold into a use (the order exists). Idempotent. */
  commit(code, userId, checkoutId, cb) {
    if (!this.promos[code]?.perUser) return cb(null, true);
    this.store.update(PromoLedger.key(code, userId), (cur) => {
      const v = cur?.value;
      if (!v || !v.holds[checkoutId]) return { result: false };
      delete v.holds[checkoutId];
      v.used++;
      return { set: v, result: true };
    }, cb);
  }

  /** Gives the held use back (the checkout failed). Idempotent. */
  release(code, userId, checkoutId, cb) {
    if (!this.promos[code]?.perUser) return cb(null, true);
    this.store.update(PromoLedger.key(code, userId), (cur) => {
      const v = cur?.value;
      if (!v || !v.holds[checkoutId]) return { result: false };
      delete v.holds[checkoutId];
      return { set: v, result: true };
    }, cb);
  }

  /** Uses committed plus held, for tests. */
  uses(code, userId) {
    const v = this.store.peek(PromoLedger.key(code, userId));
    return v ? v.used + Object.keys(v.holds).length : 0;
  }
}

/**
 * Per-user purchase limits of a product, across checkouts. Capping the
 * cart line is not enough: a shopper who starts a second checkout with a
 * new key would get a second unit. One record per product and user lists
 * the units each checkout holds (until `exp`, like the stock they go
 * with) or has bought (`exp: null`); expired entries are dropped on the
 * next write, so a record never has more entries than the limit.
 */
export class PurchaseLedger {
  /** @param {{store: import('./store.js').PartitionedStore}} o */
  constructor({ store }) {
    this.store = store;
  }

  static key(sku, userId) {
    return `limit:${sku}:${userId}`;
  }

  #write(sku, userId, change, cb) {
    this.store.update(PurchaseLedger.key(sku, userId), (cur, now) => {
      const units = cur?.value ?? {};
      for (const [k, u] of Object.entries(units)) if (u.exp !== null && u.exp <= now) delete units[k];
      return change(units, now);
    }, cb);
  }

  /** Counts `qty` for `checkoutId` if the user stays within `limit`; `ttlMs` null: bought for good. */
  #take(checkoutId, userId, { sku, qty, limit }, ttlMs, cb) {
    this.#write(sku, userId, (units, now) => {
      const others = Object.entries(units).reduce((t, [k, u]) => (k === checkoutId ? t : t + u.qty), 0);
      if (others + qty > limit) return { result: false };
      units[checkoutId] = { qty, exp: ttlMs === null || units[checkoutId]?.exp === null ? null : now + ttlMs };
      return { set: units, result: true };
    }, cb);
  }

  /** Holds units for a checkout that starts: `cb(err, ok)`, ok false when the limit is reached. */
  hold(checkoutId, userId, line, ttlMs, cb) {
    this.#take(checkoutId, userId, line, ttlMs, cb);
  }

  /** Turns the hold into a purchase. Like a late stock commit, an expired one is taken again if the limit allows it. */
  commit(checkoutId, userId, line, cb) {
    this.#take(checkoutId, userId, line, null, cb);
  }

  /** Gives the units back, held or bought (the checkout failed); `heldOnly`: a bought one stays. Idempotent. */
  release(checkoutId, userId, { sku }, cb, heldOnly = false) {
    this.#write(sku, userId, (units) => {
      if (!units[checkoutId] || (heldOnly && units[checkoutId].exp === null)) return { result: false };
      delete units[checkoutId];
      return Object.keys(units).length ? { set: units, result: true } : { del: true, result: true };
    }, cb);
  }
}
