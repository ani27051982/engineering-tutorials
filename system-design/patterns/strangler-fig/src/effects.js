/**
 * Side effects that leave the system: charging a card and sending mail.
 * These are what make shadow traffic dangerous. A mirrored GET is
 * harmless; a mirrored POST /orders that reaches a real payment provider
 * charges the customer a second time.
 *
 * The new services therefore never call a provider directly: they get an
 * `effects` port per request, the real one for live traffic and
 * `dryRunEffects()` when the facade marks the request `X-Shadow: dry-run`.
 * The real provider also refuses a call made on behalf of a shadow request
 * (fail closed), so a missing check somewhere is an error in the logs, not
 * a second charge.
 * @module effects
 *
 * @author Animesh Kumar Dubey
 */

/** A fake card processor that records every charge. */
export class PaymentProvider {
  constructor() {
    this.charges = [];
    this.byKey = new Map();
  }

  /**
   * @param {{orderId: string, customerId: string, amountCents: number, currency: string, idempotencyKey: string, by: string, shadow?: boolean}} c
   * @returns {{chargeId: string, duplicate: boolean}}
   */
  charge(c) {
    if (c.shadow) throw new Error(`refusing a real charge for a shadow request (${c.by})`);
    const seen = this.byKey.get(c.idempotencyKey);
    if (seen) return { chargeId: seen.chargeId, duplicate: true };
    const rec = { ...c, chargeId: `ch_${this.charges.length + 1}` };
    this.charges.push(rec);
    this.byKey.set(c.idempotencyKey, rec);
    return { chargeId: rec.chargeId, duplicate: false };
  }

  /** Charges per customer purchase: more than one for a purchase is a double charge. */
  doubleCharges() {
    const perPurchase = new Map();
    for (const c of this.charges) perPurchase.set(c.purchase, (perPurchase.get(c.purchase) ?? 0) + 1);
    return [...perPurchase.values()].filter((n) => n > 1).length;
  }
}

/** A fake mail sender. */
export class Mailer {
  constructor() {
    this.sent = [];
  }

  send(m) {
    if (m.shadow) throw new Error(`refusing to send mail for a shadow request (${m.by})`);
    this.sent.push(m);
    return { sent: true };
  }
}

/** The real effects. */
export const liveEffects = (payments, mailer) => ({ dryRun: false, charge: (c) => payments.charge(c), mail: (m) => mailer.send(m) });

/** Effects for a shadow request: compute everything, send nothing. */
export function dryRunEffects() {
  const would = { charges: 0, mails: 0 };
  return {
    dryRun: true,
    would,
    charge: () => {
      would.charges++;
      return { chargeId: 'ch_dry_run', duplicate: false };
    },
    mail: () => {
      would.mails++;
      return { sent: false };
    },
  };
}
