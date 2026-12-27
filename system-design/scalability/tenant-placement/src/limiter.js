/**
 * The limit per customer at the front door: a token bucket. Its size comes from the plan and from the kind of place
 * the customer lives in: on a shared server nobody may take more than a part of it, on their own server they may use
 * all of it. The burst is what makes the difference between "at once" and "after some seconds" in the simulations.
 * @module limiter
 *
 * @author Animesh Kumar Dubey
 */

/** Requests a second and burst, per plan, for customers on a shared and on their own server. Inputs, not advice. */
export const PLANS = Object.freeze({
  starter: { shared: { rate: 10, burst: 40 }, own: { rate: 40, burst: 160 } },
  business: { shared: { rate: 40, burst: 160 }, own: { rate: 300, burst: 1200 } },
  enterprise: { shared: { rate: 60, burst: 240 }, own: { rate: 2000, burst: 8000 } },
});

/** One bucket per customer, counted in this gateway only. */
export class Limiter {
  constructor() {
    this.buckets = new Map();
  }

  /**
   * Takes one token.
   * @param {string} tenant @param {{rate: number, burst: number}} limit @param {number} now ms
   * @returns {number} 0 if the request may pass, otherwise the ms until the next token
   */
  take(tenant, { rate, burst }, now) {
    const b = this.buckets.get(tenant) ?? { tokens: burst, at: now };
    // A customer who has moved gets the new limit from here on, without a full new burst.
    const tokens = Math.min(burst, b.tokens + (Math.max(0, now - b.at) * rate) / 1000);
    const ok = tokens >= 1;
    this.buckets.set(tenant, { tokens: ok ? tokens - 1 : tokens, at: now });
    return ok ? 0 : Math.ceil(((1 - tokens) * 1000) / rate);
  }
}
