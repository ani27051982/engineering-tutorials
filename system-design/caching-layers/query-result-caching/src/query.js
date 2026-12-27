/**
 * The queries this lesson caches, and nothing more:
 *
 *   SELECT id, name, category, price, rating, stock > 0 AS inStock
 *   FROM products
 *   WHERE category = ? AND price BETWEEN ? AND ? AND stock > 0
 *   ORDER BY price | rating [DESC], id [DESC] LIMIT ? OFFSET ?
 *
 *   SELECT COUNT(*) FROM products WHERE (the same filters)
 *
 * `normaliseQuery` fills in every default, so two spellings of one query get
 * one cache key. The functions below say what a query means for one row
 * (`matches`) and for two rows (`comparePosition`). The table, the
 * invalidation rules and the in-place updates all use these same two
 * functions, so they cannot disagree about which rows belong to a result.
 * @module query
 *
 * @author Animesh Kumar Dubey
 */

/** Prices are whole cents from 0 to 2^20 - 1; the range index relies on this domain. */
export const MAX_PRICE = 2 ** 20 - 1;

/** The group that holds queries with no category filter. */
export const ANY = '*';

/** The largest page a client may ask for. */
export const MAX_LIMIT = 100;

/** Thrown for a query or a product that is not valid; the HTTP layer answers 400. */
export class InvalidInput extends Error {}

const CATEGORY = /^[a-z][a-z0-9-]{0,31}$/;

/** @returns {number} the value, when it is an integer in [min, max] */
export function integer(name, value, min, max) {
  if (!Number.isInteger(value) || value < min || value > max) throw new InvalidInput(`${name} must be an integer from ${min} to ${max}`);
  return value;
}

/** @returns {string} the value, when it is a valid category name */
export function categoryName(value) {
  if (typeof value !== 'string' || !CATEGORY.test(value)) throw new InvalidInput('category must be a lower-case name');
  return value;
}

/**
 * @typedef {object} Query a normalised query
 * @property {'list'|'count'} kind
 * @property {string|null} category null means every category
 * @property {number} minPrice inclusive, in cents
 * @property {number} maxPrice inclusive, in cents
 * @property {boolean} inStock true keeps only rows with stock > 0
 * @property {'price'|'rating'} sort
 * @property {1|-1} dir
 * @property {number} limit
 * @property {number} offset
 * @property {string} key the cache key
 */

/**
 * @param {Partial<Query>} [q]
 * @returns {Query}
 */
export function normaliseQuery(q = {}) {
  const kind = q.kind ?? 'list';
  if (kind !== 'list' && kind !== 'count') throw new InvalidInput('kind must be list or count');
  const category = q.category == null ? null : categoryName(q.category);
  const minPrice = integer('minPrice', q.minPrice ?? 0, 0, MAX_PRICE);
  const maxPrice = integer('maxPrice', q.maxPrice ?? MAX_PRICE, 0, MAX_PRICE);
  if (minPrice > maxPrice) throw new InvalidInput('minPrice must not be above maxPrice');
  const inStock = q.inStock === true;
  const where = `${category ?? ANY}|${minPrice}-${maxPrice}|${inStock ? 'in-stock' : 'all'}`;
  const filter = { kind, category, minPrice, maxPrice, inStock };
  // Order and page mean nothing for a count, so they must not split its key.
  if (kind === 'count') return { ...filter, sort: 'price', dir: 1, limit: 0, offset: 0, key: `count|${where}` };
  const sort = q.sort ?? 'price';
  if (sort !== 'price' && sort !== 'rating') throw new InvalidInput('sort must be price or rating');
  const dir = q.dir === -1 ? -1 : 1;
  const limit = integer('limit', q.limit ?? 10, 1, MAX_LIMIT);
  const offset = integer('offset', q.offset ?? 0, 0, 10_000);
  return { ...filter, sort, dir, limit, offset, key: `list|${where}|${sort}${dir === 1 ? '' : ' desc'}|${limit}+${offset}` };
}

/** @returns {boolean} true when the row satisfies the WHERE clause */
export function matches(q, row) {
  return (q.category === null || q.category === row.category) && row.price >= q.minPrice && row.price <= q.maxPrice && (!q.inStock || row.inStock);
}

/**
 * The ORDER BY clause: negative when `a` comes before `b`. The id breaks
 * ties, so no two rows share a position. Without that, "the last row of the
 * page" would not be a boundary.
 */
export function comparePosition(q, a, b) {
  return q.dir * (a[q.sort] - b[q.sort] || a.id - b.id);
}

/** The columns a result shows. The exact stock is not one of them. */
export function visible(row) {
  return { id: row.id, name: row.name, category: row.category, price: row.price, rating: row.rating, inStock: row.inStock };
}

/** @returns {boolean} true when no query result can tell the two row images apart */
export function sameVisible(a, b) {
  return a.id === b.id && a.name === b.name && a.category === b.category && a.price === b.price && a.rating === b.rating && a.inStock === b.inStock;
}
