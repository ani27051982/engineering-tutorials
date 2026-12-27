/**
 * The WEB BFF. Owned and deployed by the web team together with the web
 * app (so it needs no versioned routes: the page and its BFF ship as one).
 * A desktop browser on a fast link wants richer screens than a phone:
 *
 * - page numbers with totals (a pager), 24 cards per page, each with brand,
 *   a blurb, price with the list price and discount, rating and count,
 *   badges;
 * - a detail page with every image in two sizes, specs, the rating
 *   histogram, five reviews and twelve similar products, each a full card.
 *   Those twelve cards are where the N+1 trap lives: recommendations
 *   return ids, and each card needs the product, its price and its rating.
 *   Batching (DataLoader) turns 36 calls into 3.
 * - read-your-writes for reviews: posting a review returns a consistency
 *   token; sending it back makes every BFF instance bypass its cached
 *   (older) review summary for that product.
 * @module web-bff
 *
 * @author Animesh Kumar Dubey
 */

import { FULL, createClients } from './client.js';
import { RequestContext } from './context.js';
import { BffError } from './errors.js';
import { optionsFor, partialOf } from './mobile-bff.js';
import { imageAt, priceView, roundRating, truncate } from './shared/display.js';

/** Web team's settings. */
export const WEB = Object.freeze({
  budgetMs: 1000,
  pageSize: 24,
  maxPageSize: 48,
  recommended: 12,
  similar: 12,
  reviews: 5,
  recsSectionMs: 300,
  ratingsMs: 250,
  deadlines: {
    catalog: { list: 300, getMany: 250 },
    pricing: { getMany: 200 },
    reviews: { summaries: 200, list: 250, add: 500 },
    recommendations: { forUser: 200, similar: 200 },
  },
  cacheTtlMs: {
    catalog: { list: 2000, getMany: 5000 },
    pricing: { getMany: 1000 },
    reviews: { summaries: 5000, list: 5000 },
    recommendations: { similar: 10_000 },
  },
});

/**
 * Parses "reviews:p0042:7,reviews:p0043:2" into "service:key" -> version.
 * Malformed parts are ignored (a token only ever makes reads fresher).
 * @param {string|undefined} header
 * @returns {Map<string, number>}
 */
export function parseConsistencyTokens(header) {
  const out = new Map();
  if (typeof header !== 'string' || header.length > 1000) return out;
  for (const part of header.split(',')) {
    const m = /^\s*(reviews|pricing):(p\d{4}):(\d{1,9})\s*$/.exec(part);
    if (m) out.set(`${m[1]}:${m[2]}`, Math.max(Number(m[3]), out.get(`${m[1]}:${m[2]}`) ?? 0));
  }
  return out;
}

const webCard = (p, price, rating) => ({
  id: p.id,
  name: p.name,
  brand: p.brand,
  blurb: truncate(p.description, 160),
  price: price ? priceView(price) : null,
  images: { card: imageAt(p.images[0], 400), zoom: imageAt(p.images[0], 1200) },
  rating: rating ? { average: roundRating(rating.average), count: rating.count } : null,
  badges: [...(price && priceView(price).discountPct > 0 ? ['sale'] : []), ...(p.status !== 'active' ? ['out of stock'] : [])],
});

export class WebBff {
  /**
   * @param {object} o same as MobileBff
   */
  constructor({ transport, timers, options = FULL, metrics = null, rand = Math.random, config = WEB }) {
    this.name = 'web';
    this.timers = timers;
    this.config = config;
    this.clients = createClients({ transport, timers, bff: 'web', deadlines: config.deadlines, options: optionsFor(config, options), metrics, rand });
  }

  /** @param {{requestId?: string, minVersions?: Map, log?: object}} [req] */
  context(req = {}) {
    return new RequestContext({ timers: this.timers, budgetMs: this.config.budgetMs, ...req });
  }

  /**
   * Ids -> full web cards: product, price and rating for each, three batch
   * calls. Cards without ratings are still worth showing, so the ratings are
   * an optional section of their own, `<section>Ratings` in `partial`.
   */
  async #cards(ctx, section, ids) {
    const { catalog, pricing, reviews } = this.clients;
    const [products, prices, ratings] = await Promise.all([
      catalog.loadMany(ctx, 'getMany', ids),
      pricing.loadMany(ctx, 'getMany', ids),
      ctx.optional(`${section}Ratings`, this.config.ratingsMs, () => reviews.loadMany(ctx, 'summaries', ids), ids.map(() => null)),
    ]);
    return ids.flatMap((_, i) => (products[i] && prices[i] ? [webCard(products[i], prices[i], ratings[i])] : []));
  }

  /**
   * GET /web/products?page=&pageSize=
   * @param {import('./context.js').RequestContext} ctx
   * @param {{userId: string, page?: number, pageSize?: number}} q
   */
  async products(ctx, { userId, page = 1, pageSize = this.config.pageSize }) {
    if (!Number.isInteger(page) || page < 1) throw new BffError(400, '"page" must be a positive integer');
    if (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > this.config.maxPageSize) throw new BffError(400, `"pageSize" must be 1 to ${this.config.maxPageSize}`);
    const { catalog, pricing, reviews, recommendations } = this.clients;
    const pageP = ctx.critical('catalog', () => catalog.call(ctx, 'list', { offset: (page - 1) * pageSize, limit: pageSize })).then(async (list) => {
      const ids = list.items.map((p) => p.id);
      const [prices, ratings] = await Promise.all([
        ctx.critical('pricing', () => pricing.loadMany(ctx, 'getMany', ids)),
        ctx.optional('ratings', this.config.ratingsMs, () => reviews.loadMany(ctx, 'summaries', ids), ids.map(() => null)),
      ]);
      return {
        items: list.items.map((p, i) => webCard(p, prices[i], ratings[i])),
        page,
        pageSize,
        totalItems: list.total,
        totalPages: Math.ceil(list.total / pageSize),
      };
    });
    const recommendedP = ctx.optional('recommended', this.config.recsSectionMs, async () => {
      const r = await recommendations.call(ctx, 'forUser', { userId, limit: this.config.recommended });
      return this.#cards(ctx, 'recommended', r.ids);
    }, []);
    const [body, recommended] = await Promise.all([pageP, recommendedP]);
    return { ...body, recommended, ...partialOf(ctx) };
  }

  /**
   * GET /web/products/:id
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
    const reviewsP = ctx.optional('reviews', this.config.ratingsMs, () => reviews.call(ctx, 'list', { productId: id, limit: this.config.reviews }), null);
    const similarP = ctx.optional('similar', this.config.recsSectionMs, async () => {
      const r = await recommendations.call(ctx, 'similar', { productId: id, limit: this.config.similar });
      return this.#cards(ctx, 'similar', r.ids);
    }, []);
    const [p, price, rating, list, similar] = await Promise.all([productP, priceP, ratingP, reviewsP, similarP]);
    return {
      product: {
        id: p.id,
        name: p.name,
        brand: p.brand,
        category: p.category,
        description: p.description,
        specs: p.specs,
        images: p.images.map((u) => ({ src: imageAt(u, 800), zoom: imageAt(u, 1600) })),
        inStock: p.status === 'active',
      },
      price: price ? priceView(price) : null,
      rating: rating ? { average: roundRating(rating.average), count: rating.count, histogram: rating.histogram } : null,
      reviews: list ? {
        total: list.total,
        items: list.items.map((r) => ({ id: r.id, stars: r.stars, title: r.title, text: truncate(r.text, 600), author: r.author, date: r.createdAt.slice(0, 10) })),
      } : null,
      similar,
      ...partialOf(ctx),
    };
  }

  /**
   * POST /web/products/:id/reviews {stars, text}  (Idempotency-Key header)
   * @returns {Promise<{review: object, duplicate: boolean, consistencyToken: string}>}
   */
  async addReview(ctx, { id, userId, stars, text, idempotencyKey }) {
    if (!Number.isInteger(stars) || stars < 1 || stars > 5) throw new BffError(400, '"stars" must be an integer from 1 to 5');
    if (typeof text !== 'string' || text.length < 1 || text.length > 2000) throw new BffError(400, '"text" must be 1 to 2000 characters');
    if (typeof idempotencyKey !== 'string' || !/^[A-Za-z0-9._:-]{1,64}$/.test(idempotencyKey)) throw new BffError(400, 'Idempotency-Key header required');
    const { reviews } = this.clients;
    const r = await ctx.critical('reviews', () => reviews.write(ctx, 'add', { productId: id, userId, stars, text, idempotencyKey }));
    // This instance drops its copy; the token covers every OTHER instance.
    reviews.invalidate('summaries', id, r.version);
    reviews.invalidateCall('list', { productId: id, limit: this.config.reviews }, r.version);
    return { review: r.review, duplicate: r.duplicate, consistencyToken: `reviews:${id}:${r.version}` };
  }
}
