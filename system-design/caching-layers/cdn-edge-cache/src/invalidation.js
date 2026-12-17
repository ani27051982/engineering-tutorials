/**
 * Invalidation. Two ways to make a CDN show new content:
 *
 * 1. Purge: tell every node to drop (or mark stale) an object, by URL or by
 *    surrogate key (a tag the origin put on many objects, such as
 *    `article-42` on the article page, its AMP page and its JSON). The
 *    purge travels to every PoP over the control plane, so it lands at
 *    different times: until it lands, that PoP still serves the old copy.
 *    That window is the consistency cost of purging; this lesson measures
 *    it (stale responses served after the purge was issued).
 * 2. Versioned URLs (cache busting): never change an object, publish a new
 *    one under a new name (`/static/app.r2.js`) and change the page that
 *    links to it. No purge, no window, old pages keep working; but the page
 *    that holds the link must itself be purged or short-lived.
 *
 * Order matters with tiers: purging the edges before the shield lets an
 * edge refill from a shield that still has the old copy, and then keep it
 * for a whole TTL. `PurgeBus` therefore purges inner tiers first and only
 * then the edges (`order: 'inner-first'`); `'parallel'` is the bug.
 *
 * Purge messages can be lost; each delivery is retried every `retryMs`
 * until it is acknowledged, so a purge is eventually applied everywhere,
 * and the TTL bounds staleness even if the control plane is down.
 * @module invalidation
 *
 * @author Animesh Kumar Dubey
 */

export class PurgeBus {
  /**
   * @param {object} o
   * @param {object} o.timers
   * @param {(target: object) => number} o.delayMs propagation delay to one shield or PoP
   * @param {'inner-first'|'parallel'} [o.order]
   * @param {number} [o.lossRate] share of deliveries lost (then retried)
   * @param {number} [o.retryMs]
   * @param {() => number} [o.rand]
   */
  constructor({ timers, delayMs, order = 'inner-first', lossRate = 0, retryMs = 500, rand = Math.random }) {
    Object.assign(this, { timers, delayMs, order, lossRate, retryMs, rand });
    this.log = [];
  }

  async #deliver(target, tier, apply) {
    let wait = this.delayMs(target);
    let attempts = 0;
    for (;;) {
      await this.timers.sleep(wait);
      attempts++;
      if (this.lossRate > 0 && this.rand() < this.lossRate) {
        wait = this.retryMs; // no acknowledgement: send again
        continue;
      }
      return { id: target.id ?? target.name, tier, atMs: this.timers.now(), removed: apply(target), attempts };
    }
  }

  /**
   * @param {{shields: object[], pops: object[]}} targets shields (EdgeCache) and PoPs (Pop)
   * @param {{url?: string, host?: string, tag?: string, soft?: boolean}} what
   * @returns {Promise<{issuedAt: number, completedAt: number, removed: number, deliveries: object[]}>}
   */
  async purge(targets, what) {
    const issuedAt = this.timers.now();
    const apply = (t) => (what.tag !== undefined ? t.purgeTag(what.tag, { soft: what.soft }) : t.purgeUrl(what.host, what.url, { soft: what.soft }));
    let deliveries;
    if (this.order === 'inner-first') {
      const inner = await Promise.all(targets.shields.map((s) => this.#deliver(s, 'shield', apply)));
      const outer = await Promise.all(targets.pops.map((p) => this.#deliver(p, 'edge', apply)));
      deliveries = [...inner, ...outer];
    } else {
      deliveries = await Promise.all([...targets.shields.map((s) => this.#deliver(s, 'shield', apply)), ...targets.pops.map((p) => this.#deliver(p, 'edge', apply))]);
    }
    const result = { issuedAt, completedAt: this.timers.now(), removed: deliveries.reduce((t, d) => t + d.removed, 0), deliveries };
    this.log.push({ what, issuedAt, completedAt: result.completedAt, removed: result.removed });
    return result;
  }
}

/**
 * Deterministic propagation delays per PoP: the control plane is in North
 * America; Europe and Asia are further, and one PoP in each region is slow.
 * @param {string} region @param {number} index 0..3 within the region
 * @returns {number} ms
 */
export function defaultPurgeDelay(region, index) {
  const base = { na: 60, eu: 140, ap: 260 }[region] ?? 200;
  return base + index * 45 + (index === 3 ? 900 : 0);
}

/** A regional shield is one more site on the same control plane: here it hears 200 ms after its region's nearest PoP. */
export function shieldPurgeDelay(region) {
  return defaultPurgeDelay(region, 0) + 200;
}

/**
 * The delay function PurgeBus wants, for the topology of buildCdn.
 * @param {readonly {name: string, pops: {id: string}[]}[]} regions
 * @returns {(target: {tier?: string, name?: string, id?: string}) => number}
 */
export function purgeDelays(regions) {
  const pops = new Map(regions.flatMap((r) => r.pops.map((p, i) => [p.id, defaultPurgeDelay(r.name, i)])));
  return (t) => (t.tier === 'shield' ? shieldPurgeDelay(t.name.replace(/^shield-/, '')) : pops.get(t.id));
}
