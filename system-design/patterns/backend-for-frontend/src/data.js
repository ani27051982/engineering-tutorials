/**
 * Deterministic shop data for the fake downstream services: products with
 * every field a general-purpose catalog keeps (long descriptions, image
 * lists, specs, internal warehouse fields), prices with list and sale
 * amounts, and reviews generated on demand from the product index. Same
 * seed, same bytes, so payload sizes in the goldens never drift.
 * @module data
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from './clock.js';

const WORDS = ('light durable soft warm breathable waterproof classic modern compact sturdy quiet fast ' +
  'cushioned recycled organic premium everyday travel outdoor trail city studio pro lite max ' +
  'fabric leather steel bamboo cotton wool mesh carbon ceramic glass rubber walnut oak').split(' ');
const NOUNS = 'Shoe Jacket Backpack Lamp Kettle Chair Desk Mug Bottle Headphones Speaker Watch Tent Blanket Pan Knife'.split(' ');
const BRANDS = 'Northwind Acme Fabrikam Contoso Tailspin Litware Proseware Wingtip Adatum Lucerne'.split(' ');
const CATEGORIES = ['shoes', 'outdoor', 'home', 'kitchen', 'audio', 'office', 'bags', 'accessories'];
const AUTHORS = 'ana bob cara dev eli fay gus hal ivy jon kim lev mia ned oli pam'.split(' ');

/** Zero-padded product id: p0001. */
export const productId = (i) => `p${String(i + 1).padStart(4, '0')}`;
/** Index of a product id, or -1. */
export const productIndex = (id) => (/^p\d{4}$/.test(id) ? Number(id.slice(1)) - 1 : -1);

function sentence(rand, n) {
  const words = [];
  for (let i = 0; i < n; i++) words.push(WORDS[Math.floor(rand() * WORDS.length)]);
  const s = words.join(' ');
  return s[0].toUpperCase() + s.slice(1) + '.';
}

/**
 * Builds the catalog.
 * @param {{products?: number, seed?: number}} [options]
 * @returns {{products: object[], prices: Map<string, object>, reviewCounts: number[], seed: number}}
 */
export function makeData({ products = 2000, seed = 7 } = {}) {
  const list = [];
  const prices = new Map();
  const reviewCounts = [];
  for (let i = 0; i < products; i++) {
    const rand = mulberry32(seed * 100_003 + i);
    const id = productId(i);
    const adjective = WORDS[Math.floor(rand() * 12)];
    const noun = NOUNS[i % NOUNS.length];
    const brand = BRANDS[Math.floor(rand() * BRANDS.length)];
    const category = CATEGORIES[i % CATEGORIES.length];
    const description = Array.from({ length: 4 + Math.floor(rand() * 5) }, () => sentence(rand, 8 + Math.floor(rand() * 8))).join(' ');
    const base = `https://img.example.com/${id}`;
    list.push({
      id,
      sku: `SKU-${String(100_000 + i * 7)}`,
      name: `${brand} ${adjective[0].toUpperCase()}${adjective.slice(1)} ${noun}`,
      brand,
      category,
      status: rand() < 0.94 ? 'active' : 'out_of_stock',
      description,
      images: Array.from({ length: 5 }, (_, k) => `${base}/${k + 1}.jpg`),
      specs: Object.fromEntries(['material', 'color', 'size', 'warranty', 'origin', 'care', 'fit', 'power'].map((k) => [k, WORDS[Math.floor(rand() * WORDS.length)]])),
      tags: Array.from({ length: 4 }, () => WORDS[Math.floor(rand() * WORDS.length)]),
      weightGrams: 100 + Math.floor(rand() * 4000),
      dimensionsMm: { length: 50 + Math.floor(rand() * 900), width: 50 + Math.floor(rand() * 600), height: 20 + Math.floor(rand() * 400) },
      supplierId: `sup-${Math.floor(rand() * 300)}`,
      warehouse: `w${Math.floor(rand() * 9)}`,
      createdAt: new Date(Date.UTC(2024, 0, 1) + Math.floor(rand() * 700) * 86_400_000).toISOString(),
      updatedAt: new Date(Date.UTC(2026, 0, 1) + Math.floor(rand() * 300) * 86_400_000).toISOString(),
    });
    const listCents = 999 + Math.floor(rand() * 300) * 50;
    const onSale = rand() < 0.35;
    // Sale prices are uneven on purpose (promotions in cents), so percent rounding matters.
    const amountCents = onSale ? listCents - (100 + Math.floor(rand() * Math.floor(listCents / 3))) : listCents;
    prices.set(id, {
      productId: id,
      currency: 'USD',
      amountCents,
      listCents,
      promo: onSale ? 'Seasonal sale' : null,
      taxCategory: 'standard',
      validFrom: '2026-12-01T00:00:00.000Z',
      version: 1,
    });
    reviewCounts.push(Math.floor(rand() * rand() * 400));
  }
  return { products: list, prices, reviewCounts, seed };
}

/**
 * Review number `k` of product `i`: generated on demand, so 2,000 products
 * with up to 400 reviews each cost no memory.
 * @param {number} seed @param {number} i @param {number} k
 * @returns {object}
 */
export function generatedReview(seed, i, k) {
  const rand = mulberry32(seed * 7_919 + i * 1_009 + k);
  const stars = [5, 5, 5, 4, 4, 4, 3, 2, 1, 5][Math.floor(rand() * 10)];
  return {
    id: `${productId(i)}-r${k + 1}`,
    productId: productId(i),
    stars,
    title: sentence(rand, 3 + Math.floor(rand() * 3)).slice(0, -1),
    text: Array.from({ length: 2 + Math.floor(rand() * 6) }, () => sentence(rand, 6 + Math.floor(rand() * 10))).join(' '),
    author: AUTHORS[Math.floor(rand() * AUTHORS.length)],
    verifiedPurchase: rand() < 0.7,
    helpfulVotes: Math.floor(rand() * 50),
    images: rand() < 0.2 ? [`https://img.example.com/reviews/${productId(i)}-${k}.jpg`] : [],
    createdAt: new Date(Date.UTC(2025, 0, 1) + Math.floor(rand() * 600) * 86_400_000).toISOString(),
  };
}
