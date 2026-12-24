/**
 * The shop used by the server, the examples and the simulation: a seeded
 * catalogue, the queries its pages make, and a plan of writes. The same seed
 * gives the same shop.
 * @module workload
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32, zipf } from './clock.js';
import { MAX_PRICE, normaliseQuery } from './query.js';
import { ProductTable } from './table.js';

/** Categories, most popular first. */
export const CATEGORIES = Object.freeze([
  'shoes', 'phones', 'laptops', 'watches', 'bags', 'jackets', 'books', 'toys', 'lamps', 'chairs',
  'mugs', 'tents', 'bikes', 'drones', 'cameras', 'speakers', 'keyboards', 'plants', 'rugs', 'clocks',
]);

/** The price bands a listing page offers as filters, in cents. */
export const BANDS = Object.freeze([[0, 4_999], [5_000, 9_999], [10_000, 24_999], [25_000, MAX_PRICE]]);

const pick = (rand, list) => list[Math.floor(rand() * list.length)];

/** A random product of one category; most prices are low, a few are high. */
export function randomProduct(rand, category) {
  return { category, price: 500 + Math.floor(49_500 * rand() ** 2.5), rating: 100 + Math.floor(rand() * 401), stock: rand() < 0.15 ? 0 : 1 + Math.floor(rand() * 20) };
}

/** Fills a table with `perCategory` products in each of the first `categories` categories. */
export function seedCatalogue(table, { seed = 1, categories = 20, perCategory = 200 } = {}) {
  const rand = mulberry32(seed);
  for (const category of CATEGORIES.slice(0, categories)) for (let i = 0; i < perCategory; i++) table.insert(randomProduct(rand, category));
}

/** The 22 queries behind one category's pages, the most popular first. */
export function categoryQueries(category) {
  const list = (o) => normaliseQuery({ category, ...o });
  return [
    list({ sort: 'rating', dir: -1 }),
    list({ sort: 'price' }),
    list({ kind: 'count' }),
    list({ sort: 'price', inStock: true }),
    list({ sort: 'rating', dir: -1, inStock: true }),
    list({ kind: 'count', inStock: true }),
    ...BANDS.map(([minPrice, maxPrice]) => list({ kind: 'count', minPrice, maxPrice })),
    ...BANDS.map(([minPrice, maxPrice]) => list({ sort: 'rating', dir: -1, minPrice, maxPrice })),
    ...BANDS.map(([minPrice, maxPrice]) => list({ sort: 'price', minPrice, maxPrice })),
    list({ sort: 'rating', dir: -1, offset: 10 }),
    list({ sort: 'price', offset: 10 }),
    list({ sort: 'price', offset: 20 }),
    list({ sort: 'price', dir: -1 }),
  ];
}

/** The front page: three queries over every category. */
export function frontPageQueries() {
  return [normaliseQuery({ sort: 'rating', dir: -1 }), normaliseQuery({ sort: 'price', inStock: true }), normaliseQuery({ kind: 'count', inStock: true })];
}

/** @returns {(rand: () => number) => import('./query.js').Query} draws the next query a visitor makes */
export function queryMix({ categories = 20 } = {}) {
  const perCategory = CATEGORIES.slice(0, categories).map(categoryQueries);
  const front = frontPageQueries();
  const category = zipf(categories, 1.0);
  const page = zipf(perCategory[0].length, 0.8);
  return (rand) => (rand() < 0.03 ? pick(rand, front) : perCategory[category(rand())][page(rand())]);
}

/**
 * Draws one write that is valid for the current table.
 * 40% a sale or a restock, 35% a price change, 8% a new product, 7% a
 * product removed, 5% a new rating, 5% a move to another category.
 * @returns {{op: 'insert', product: object}|{op: 'update', id: number, patch: object}|{op: 'delete', id: number}}
 */
export function randomWrite(rand, table, { category = pick(rand, CATEGORIES) } = {}) {
  const u = rand();
  const rows = table.groups.get(category).price.rows;
  if (u < 0.08 || rows.length === 0) return { op: 'insert', product: randomProduct(rand, category) };
  const row = pick(rand, rows);
  if (u < 0.15) return { op: 'delete', id: row.id };
  if (u < 0.55) return { op: 'update', id: row.id, patch: { stock: row.stock > 0 ? row.stock - 1 : 20 } };
  if (u < 0.9) return { op: 'update', id: row.id, patch: { price: Math.min(MAX_PRICE, Math.max(100, Math.round(row.price * (0.8 + 0.4 * rand())))) } };
  if (u < 0.95) return { op: 'update', id: row.id, patch: { rating: 100 + Math.floor(rand() * 401) } };
  return { op: 'update', id: row.id, patch: { category: pick(rand, CATEGORIES) } };
}

/** Runs one planned write. */
export function applyWrite(table, write) {
  if (write.op === 'insert') return table.insert(write.product);
  if (write.op === 'delete') return table.remove(write.id);
  return table.update(write.id, write.patch);
}

/** A table filled with the shop, and its clock. */
export function shopTable({ now = () => 0, ...seed } = {}) {
  const table = new ProductTable({ now });
  seedCatalogue(table, seed);
  return table;
}
