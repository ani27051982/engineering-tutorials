/**
 * The alternative a BFF replaces: ONE general-purpose aggregation gateway
 * for every client. It does fan out server side (one round trip per screen)
 * and batches, but because it serves everyone it must:
 *
 * - return the UNION of what every client needs: whole product documents
 *   (internal fields included), raw prices and summaries, ten full reviews,
 *   24 items per page whatever the screen;
 * - use one timeout for everything (1 s per call) and treat every part as
 *   required, because it cannot know that the phone's home screen is fine
 *   without recommendations while the checkout page is not.
 *
 * So a phone pays web-sized payloads, and one slow recommendation call
 * delays or fails the whole screen. This is the baseline in the load test.
 * @module gateway
 *
 * @author Animesh Kumar Dubey
 */

import { createClients } from './client.js';
import { RequestContext } from './context.js';
import { BffError } from './errors.js';

/** One size for every client. */
export const GATEWAY = Object.freeze({
  budgetMs: 10_000, // no overall budget to speak of: each call has its own timeout
  pageSize: 24,
  recommended: 12,
  similar: 12,
  reviews: 10,
  callTimeoutMs: 1000,
});

/** Batching only: no shared cache, no coalescing, no breaker, no retries. */
export const GATEWAY_OPTIONS = Object.freeze({
  batching: true,
  coalescing: false,
  sharedCache: false,
  cacheTtlMs: {},
  maxBatch: 100,
  limiter: null,
  breaker: null,
  retry: null,
  checkContracts: true,
});

const merged = (p, price, summary) => ({ ...p, price, reviewSummary: summary });

export class GenericGateway {
  /** @param {{transport: object, timers: object, metrics?: object, config?: object}} o */
  constructor({ transport, timers, metrics = null, config = GATEWAY, options = GATEWAY_OPTIONS }) {
    this.name = 'gateway';
    this.timers = timers;
    this.config = config;
    const t = config.callTimeoutMs;
    const deadlines = { catalog: { default: t }, pricing: { default: t }, reviews: { default: t }, recommendations: { default: t } };
    this.clients = createClients({ transport, timers, bff: 'gateway', deadlines, options, metrics });
  }

  /** @param {{requestId?: string, log?: object}} [req] */
  context(req = {}) {
    return new RequestContext({ timers: this.timers, budgetMs: this.config.budgetMs, ...req });
  }

  async #hydrate(ctx, ids) {
    const { catalog, pricing, reviews } = this.clients;
    const [products, prices, summaries] = await Promise.all([
      catalog.loadMany(ctx, 'getMany', ids), pricing.loadMany(ctx, 'getMany', ids), reviews.loadMany(ctx, 'summaries', ids)]);
    return ids.flatMap((_, i) => (products[i] ? [merged(products[i], prices[i], summaries[i])] : []));
  }

  /** GET /gateway/products?page= */
  async products(ctx, { userId, page = 1 }) {
    if (!Number.isInteger(page) || page < 1) throw new BffError(400, '"page" must be a positive integer');
    const { catalog, pricing, reviews, recommendations } = this.clients;
    const size = this.config.pageSize;
    return ctx.critical('gateway', async () => {
      const [list, recs] = await Promise.all([
        catalog.call(ctx, 'list', { offset: (page - 1) * size, limit: size }),
        recommendations.call(ctx, 'forUser', { userId, limit: this.config.recommended }),
      ]);
      const ids = list.items.map((p) => p.id);
      const [prices, summaries, recommended] = await Promise.all([
        pricing.loadMany(ctx, 'getMany', ids), reviews.loadMany(ctx, 'summaries', ids), this.#hydrate(ctx, recs.ids)]);
      return { items: list.items.map((p, i) => merged(p, prices[i], summaries[i])), page, pageSize: size, total: list.total, recommended };
    });
  }

  /** GET /gateway/products/:id */
  async product(ctx, { id }) {
    const { catalog, pricing, reviews, recommendations } = this.clients;
    return ctx.critical('gateway', async () => {
      const [p, price, summary, list, similar] = await Promise.all([
        catalog.load(ctx, 'getMany', id),
        pricing.load(ctx, 'getMany', id),
        reviews.load(ctx, 'summaries', id),
        reviews.call(ctx, 'list', { productId: id, limit: this.config.reviews }),
        recommendations.call(ctx, 'similar', { productId: id, limit: this.config.similar }).then((r) => this.#hydrate(ctx, r.ids)),
      ]);
      if (!p) throw new BffError(404, 'product not found', 'not_found');
      return { ...merged(p, price, summary), reviews: list.items, reviewTotal: list.total, similar };
    });
  }
}
