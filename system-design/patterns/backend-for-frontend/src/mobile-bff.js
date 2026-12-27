/**
 * The MOBILE BFF. Owned and deployed by the mobile app team; it exists to
 * make phone screens fast on a slow, high-latency radio link:
 *
 * - one round trip per screen (the phone never talks to services directly);
 * - the smallest useful payload: a handful of fields per card, preformatted
 *   price strings, one image already sized for the screen, ratings rounded;
 * - cursor pagination (infinite scroll), 10 cards per page;
 * - a tight budget (800 ms server side) with recommendations OPTIONAL: if
 *   they are slow the screen comes back without them and says so in
 *   `partial`, instead of the whole screen waiting.
 *
 * Versioning: phones in the field run old app builds for months, so the
 * BFF keeps serving `/mobile/v1/*` (the old shape) next to `/mobile/v2/*`
 * and counts requests per version (http_requests_total{route,status}); v1 is
 * removed when its traffic falls under the agreed floor.
 * @module mobile-bff
 *
 * @author Animesh Kumar Dubey
 */

import { FULL, createClients } from './client.js';
import { RequestContext } from './context.js';
import { BffError } from './errors.js';
import { decodeCursor, discountPercent, encodeCursor, formatMoney, imageAt, roundRating, truncate } from './shared/display.js';

/** Mobile team's settings. */
export const MOBILE = Object.freeze({
  budgetMs: 800,
  pageSize: 10,
  v1PageSize: 20,
  forYou: 4,
  similar: 4,
  recsSectionMs: 250,
  ratingsMs: 200,
  deadlines: {
    catalog: { list: 250, getMany: 200 },
    pricing: { getMany: 150 },
    reviews: { summaries: 150, list: 200, add: 500 },
    recommendations: { forUser: 150, similar: 150 },
  },
  cacheTtlMs: {
    catalog: { list: 2000, getMany: 5000 },
    pricing: { getMany: 1000 },
    reviews: { summaries: 5000, list: 5000 },
    recommendations: { similar: 10_000 },
  },
});

/** The BFF's own cache TTLs when the shared cache is on, none when it is off. */
export function optionsFor(config, options) {
  return { ...options, cacheTtlMs: options.sharedCache ? config.cacheTtlMs : {} };
}

/**
 * A copy of a BFF config with every time limit multiplied by `k`. The real
 * HTTP load run uses k = 30 so a busy CI machine does not turn into 504s
 * (that run checks correctness, not speed).
 * @template T
 * @param {T} config @param {number} k
 * @returns {T}
 */
export function scaleTimeouts(config, k) {
  if (k === 1) return config;
  const deadlines = Object.fromEntries(Object.entries(config.deadlines ?? {}).map(([s, ops]) => [s, Object.fromEntries(Object.entries(ops).map(([op, ms]) => [op, ms * k]))]));
  const out = { ...config, deadlines };
  for (const f of ['budgetMs', 'recsSectionMs', 'ratingsMs', 'callTimeoutMs']) if (config[f] !== undefined) out[f] = config[f] * k;
  return out;
}

/** `partial` lists the sections that were dropped; absent when the screen is complete. */
export const partialOf = (ctx) => (ctx.degraded.length > 0 ? { partial: [...ctx.degraded] } : {});

const card = (p, price, rating) => ({
  id: p.id,
  name: p.name,
  price: price ? formatMoney(price.amountCents, price.currency) : null,
  ...(price && discountPercent(price.listCents, price.amountCents) > 0 ? { off: discountPercent(price.listCents, price.amountCents) } : {}),
  thumb: imageAt(p.images[0], 200),
  rating: rating ? roundRating(rating.average) : null,
});

const mini = (p, price) => ({ id: p.id, name: p.name, price: formatMoney(price.amountCents, price.currency), thumb: imageAt(p.images[0], 200) });

export class MobileBff {
  /**
   * @param {object} o
   * @param {{request: Function}} o.transport
   * @param {object} o.timers
   * @param {object} [o.options] FULL or NAIVE (client.js)
   * @param {object} [o.metrics]
   * @param {() => number} [o.rand]
   * @param {object} [o.config]
   */
  constructor({ transport, timers, options = FULL, metrics = null, rand = Math.random, config = MOBILE }) {
    this.name = 'mobile';
    this.timers = timers;
    this.config = config;
    this.clients = createClients({ transport, timers, bff: 'mobile', deadlines: config.deadlines, options: optionsFor(config, options), metrics, rand });
  }

  /** @param {{requestId?: string, minVersions?: Map, log?: object}} [req] */
  context(req = {}) {
    return new RequestContext({ timers: this.timers, budgetMs: this.config.budgetMs, ...req });
  }

  /** Recommendation ids -> small cards; products or prices that are missing are skipped. */
  async #miniCards(ctx, ids) {
    const { catalog, pricing } = this.clients;
    const [products, prices] = await Promise.all([catalog.loadMany(ctx, 'getMany', ids), pricing.loadMany(ctx, 'getMany', ids)]);
    return ids.flatMap((_, i) => (products[i] && prices[i] ? [mini(products[i], prices[i])] : []));
  }

  /**
   * GET /mobile/v2/home?cursor=  (user from X-User-Id)
   * @param {import('./context.js').RequestContext} ctx
   * @param {{userId: string, cursor?: string}} q
   */
  async home(ctx, { userId, cursor }) {
    const offset = decodeCursor(cursor);
    if (offset === null) throw new BffError(400, 'invalid cursor');
    const { catalog, pricing, reviews, recommendations } = this.clients;
    const size = this.config.pageSize;
    const pageP = ctx.critical('catalog', () => catalog.call(ctx, 'list', { offset, limit: size })).then(async (list) => {
      const ids = list.items.map((p) => p.id);
      const [prices, ratings] = await Promise.all([
        ctx.critical('pricing', () => pricing.loadMany(ctx, 'getMany', ids)),
        ctx.optional('ratings', this.config.ratingsMs, () => reviews.loadMany(ctx, 'summaries', ids), ids.map(() => null)),
      ]);
      return {
        items: list.items.map((p, i) => card(p, prices[i], ratings[i])),
        next: offset + size < list.total ? encodeCursor(offset + size) : null,
      };
    });
    const forYouP = ctx.optional('forYou', this.config.recsSectionMs, async () => {
      const r = await recommendations.call(ctx, 'forUser', { userId, limit: this.config.forYou });
      return this.#miniCards(ctx, r.ids);
    }, []);
    const [page, forYou] = await Promise.all([pageP, forYouP]);
    return { ...page, forYou, ...partialOf(ctx) };
  }

  /**
   * GET /mobile/v2/products/:id
   * @param {import('./context.js').RequestContext} ctx
   * @param {{id: string, userId: string}} q
   */
  async product(ctx, { id }) {
    const { catalog, pricing, reviews, recommendations } = this.clients;
    const productP = ctx.critical('catalog', async () => {
      const p = await catalog.load(ctx, 'getMany', id);
      if (!p) throw new BffError(404, 'product not found', 'not_found');
      return p;
    });
    const priceP = ctx.critical('pricing', () => pricing.load(ctx, 'getMany', id));
    const ratingP = ctx.optional('rating', this.config.ratingsMs, () => reviews.load(ctx, 'summaries', id), null);
    const topP = ctx.optional('topReview', this.config.ratingsMs, () => reviews.call(ctx, 'list', { productId: id, limit: 1 }), null);
    const similarP = ctx.optional('similar', this.config.recsSectionMs, async () => {
      const r = await recommendations.call(ctx, 'similar', { productId: id, limit: this.config.similar });
      return this.#miniCards(ctx, r.ids);
    }, []);
    const [p, price, rating, top, similar] = await Promise.all([productP, priceP, ratingP, topP, similarP]);
    const r = top?.items?.[0];
    return {
      id: p.id,
      name: p.name,
      price: price ? formatMoney(price.amountCents, price.currency) : null,
      ...(price && discountPercent(price.listCents, price.amountCents) > 0 ? { off: discountPercent(price.listCents, price.amountCents) } : {}),
      image: imageAt(p.images[0], 750),
      inStock: p.status === 'active',
      rating: rating ? roundRating(rating.average) : null,
      reviews: rating ? rating.count : null,
      topReview: r ? { stars: r.stars, text: truncate(r.text, 140) } : null,
      similar,
      ...partialOf(ctx),
    };
  }

  /**
   * GET /mobile/v1/home?page=  The legacy shape still used by old app builds:
   * page numbers, 20 per page, price in cents, the full-size image, no ratings.
   */
  async homeV1(ctx, { page = 1 }) {
    if (!Number.isInteger(page) || page < 1) throw new BffError(400, '"page" must be a positive integer');
    const size = this.config.v1PageSize;
    const { catalog, pricing } = this.clients;
    const list = await ctx.critical('catalog', () => catalog.call(ctx, 'list', { offset: (page - 1) * size, limit: size }));
    const ids = list.items.map((p) => p.id);
    const prices = await ctx.critical('pricing', () => pricing.loadMany(ctx, 'getMany', ids));
    return {
      products: list.items.map((p, i) => ({ id: p.id, title: p.name, priceCents: prices[i]?.amountCents ?? null, imageUrl: p.images[0] })),
      page,
      hasMore: page * size < list.total,
    };
  }

  /** GET /mobile/v1/products/:id  Legacy detail: no reviews, no recommendations. */
  async productV1(ctx, { id }) {
    const { catalog, pricing } = this.clients;
    const [p, price] = await Promise.all([
      ctx.critical('catalog', () => catalog.load(ctx, 'getMany', id)),
      ctx.critical('pricing', () => pricing.load(ctx, 'getMany', id)),
    ]);
    if (!p) throw new BffError(404, 'product not found', 'not_found');
    return { id: p.id, title: p.name, priceCents: price?.amountCents ?? null, imageUrl: p.images[0], description: p.description };
  }
}
