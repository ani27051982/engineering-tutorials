/**
 * The four general-purpose downstream services every client shares:
 * catalog, pricing, reviews and recommendations. They are deliberately
 * "generic": they answer with every field they own, batch endpoints answer
 * in their own order (sorted by id, missing ids left out), and none of
 * them knows what a phone screen is. The BFFs shape their answers.
 *
 * Each service is a plain object with `handle(op, args)`; the same object
 * is served over HTTP by downstream-http.js (tests bind it on port 0) and
 * called in process by the simulation's transport. `OPS` is the one
 * description of every operation (HTTP method, path, parameter types),
 * used by the HTTP server, the HTTP transport and the contract checks.
 * @module services
 *
 * @author Animesh Kumar Dubey
 */

import { generatedReview, makeData, productIndex } from './data.js';
import { ServiceError } from './errors.js';

/** Largest batch any batch endpoint accepts. */
export const MAX_BATCH = 100;

/**
 * Every operation: method, path under the service, parameter types
 * ('int', 'ids' = comma-separated list, 'string', '?' suffix = optional)
 * and, for batch reads, the name of the key list.
 */
export const OPS = Object.freeze({
  catalog: {
    list: { method: 'GET', path: '/products', params: { offset: 'int', limit: 'int', category: 'string?' } },
    getMany: { method: 'GET', path: '/products/batch', params: { ids: 'ids' }, batch: 'ids' },
  },
  pricing: {
    getMany: { method: 'GET', path: '/prices', params: { ids: 'ids' }, batch: 'ids' },
    set: { method: 'POST', path: '/prices', params: { productId: 'string', amountCents: 'int' } },
  },
  reviews: {
    summaries: { method: 'GET', path: '/summaries', params: { ids: 'ids' }, batch: 'ids' },
    list: { method: 'GET', path: '/reviews', params: { productId: 'string', limit: 'int' } },
    add: { method: 'POST', path: '/reviews', params: { productId: 'string', userId: 'string', stars: 'int', text: 'string', idempotencyKey: 'string' } },
  },
  recommendations: {
    forUser: { method: 'GET', path: '/for-user', params: { userId: 'string', limit: 'int' } },
    similar: { method: 'GET', path: '/similar', params: { productId: 'string', limit: 'int' } },
  },
});

/** Names of the downstream services. */
export const SERVICES = Object.freeze(Object.keys(OPS));

/**
 * Validates and normalises arguments against an operation's parameter types.
 * @param {string} service @param {string} op @param {object} args
 * @returns {object}
 */
export function validateArgs(service, op, args) {
  const spec = OPS[service]?.[op];
  if (!spec) throw new ServiceError(404, `unknown operation ${service}.${op}`);
  const out = {};
  for (const [name, type] of Object.entries(spec.params)) {
    const optional = type.endsWith('?');
    const kind = optional ? type.slice(0, -1) : type;
    const v = args?.[name];
    if (v === undefined || v === null || v === '') {
      if (optional) continue;
      throw new ServiceError(400, `"${name}" is required`);
    }
    if (kind === 'int') {
      if (!Number.isInteger(v) || v < 0) throw new ServiceError(400, `"${name}" must be a non-negative integer`);
    } else if (kind === 'ids') {
      if (!Array.isArray(v) || v.length === 0 || v.some((x) => typeof x !== 'string')) throw new ServiceError(400, `"${name}" must be a non-empty list`);
      if (v.length > MAX_BATCH) throw new ServiceError(400, `at most ${MAX_BATCH} ids per batch`);
    } else if (typeof v !== 'string' || v.length > 2000) throw new ServiceError(400, `"${name}" must be a string`);
    out[name] = v;
  }
  return out;
}

/** Sorted, de-duplicated ids: batch endpoints answer in their own order. */
const sortedUnique = (ids) => [...new Set(ids)].sort();

/**
 * Creates the four services over one data set.
 * @param {ReturnType<typeof makeData>} [data]
 * @returns {Record<string, {name: string, handle: (op: string, args: object) => object}>}
 */
export function createServices(data = makeData()) {
  const { products, prices, reviewCounts, seed } = data;
  const byId = (id) => {
    const i = productIndex(id);
    return i >= 0 && i < products.length ? products[i] : undefined;
  };

  // Reviews written through the API, newest first, and a version per product
  // that moves on every write (the read-your-writes token compares it).
  const added = new Map();
  const versions = new Map();
  const idempotency = new Map();
  const summaryCache = new Map();
  const summaryOf = (id) => {
    const i = productIndex(id);
    let base = summaryCache.get(id);
    if (!base) {
      const histogram = [0, 0, 0, 0, 0];
      for (let k = 0; k < reviewCounts[i]; k++) histogram[generatedReview(seed, i, k).stars - 1]++;
      base = histogram;
      summaryCache.set(id, base);
    }
    const histogram = [...base];
    for (const r of added.get(id) ?? []) histogram[r.stars - 1]++;
    const count = histogram.reduce((a, b) => a + b, 0);
    const average = count === 0 ? 0 : Math.round((histogram.reduce((t, n, s) => t + n * (s + 1), 0) / count) * 100) / 100;
    return { productId: id, average, count, histogram, version: versions.get(id) ?? 1 };
  };

  const catalog = {
    list({ offset, limit, category }) {
      if (limit > MAX_BATCH) throw new ServiceError(400, `limit must be at most ${MAX_BATCH}`);
      const all = category ? products.filter((p) => p.category === category) : products;
      return { items: all.slice(offset, offset + limit), total: all.length, offset };
    },
    getMany({ ids }) {
      const items = sortedUnique(ids).map(byId).filter(Boolean);
      return { items };
    },
  };

  const pricing = {
    getMany({ ids }) {
      return { items: sortedUnique(ids).map((id) => prices.get(id)).filter(Boolean) };
    },
    set({ productId, amountCents }) {
      const old = prices.get(productId);
      if (!old) throw new ServiceError(404, 'unknown product');
      const price = { ...old, amountCents, promo: amountCents < old.listCents ? 'Price drop' : null, version: old.version + 1 };
      prices.set(productId, price);
      return { price };
    },
  };

  const reviews = {
    summaries({ ids }) {
      return { items: sortedUnique(ids).filter(byId).map(summaryOf) };
    },
    list({ productId, limit }) {
      const i = productIndex(productId);
      if (!byId(productId)) throw new ServiceError(404, 'unknown product');
      const own = added.get(productId) ?? [];
      const items = own.slice(0, limit);
      for (let k = 0; items.length < limit && k < reviewCounts[i]; k++) items.push(generatedReview(seed, i, reviewCounts[i] - 1 - k));
      return { items, total: own.length + reviewCounts[i], version: versions.get(productId) ?? 1 };
    },
    add({ productId, userId, stars, text, idempotencyKey }) {
      if (!byId(productId)) throw new ServiceError(404, 'unknown product');
      if (stars < 1 || stars > 5) throw new ServiceError(400, '"stars" must be 1 to 5');
      const key = `${userId}:${idempotencyKey}`;
      const seen = idempotency.get(key);
      if (seen) {
        // The same key with another review is a client bug, not a retry: answering
        // "duplicate" would drop the second review without a word.
        const same = seen.review.productId === productId && seen.review.stars === stars && seen.review.text === text;
        if (!same) throw new ServiceError(422, 'this Idempotency-Key was already used for a different review');
        return { review: seen.review, version: seen.version, duplicate: true };
      }
      const version = (versions.get(productId) ?? 1) + 1;
      versions.set(productId, version);
      const review = { id: `${productId}-u${version}`, productId, stars, title: '', text, author: userId, verifiedPurchase: false, helpfulVotes: 0, images: [], createdAt: '2026-12-17T00:00:00.000Z' };
      added.set(productId, [review, ...(added.get(productId) ?? [])]);
      idempotency.set(key, { review, version });
      return { review, version, duplicate: false };
    },
  };

  const n = products.length;
  const recommendations = {
    forUser({ userId, limit }) {
      let h = 2166136261;
      for (const ch of userId) h = Math.imul(h ^ ch.charCodeAt(0), 16777619) >>> 0;
      const ids = Array.from({ length: Math.min(limit, 50) }, (_, k) => products[(h + k * 37) % n].id);
      return { ids, scores: ids.map((_, k) => Math.round((0.98 - k * 0.03) * 100) / 100), model: 'two-tower-v3' };
    },
    similar({ productId, limit }) {
      const i = productIndex(productId);
      if (!byId(productId)) throw new ServiceError(404, 'unknown product');
      const ids = Array.from({ length: Math.min(limit, 50) }, (_, k) => products[(i + 8 * (k + 1)) % n].id);
      return { ids, scores: ids.map((_, k) => Math.round((0.95 - k * 0.02) * 100) / 100), model: 'item2vec-v7' };
    },
  };

  const impl = { catalog, pricing, reviews, recommendations };
  return Object.fromEntries(SERVICES.map((name) => [name, {
    name,
    handle(op, args) {
      const clean = validateArgs(name, op, args);
      return impl[name][op](clean);
    },
  }]));
}
