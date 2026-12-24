/**
 * A small in-memory `products` table with the indexes the queries need and a
 * log sequence number (LSN) that goes up by one on every commit. It stands in
 * for a database primary; `database.js` adds time and a connection limit.
 *
 * Per category (and once for all categories) the table keeps two sorted
 * indexes, (price, id) and (rating, id). A list walks one of them in order
 * and stops when the page is full. A count walks the price range.
 *
 * Rows are immutable: an update stores a new object. A change therefore
 * carries the OLD and the NEW image of the row, and both stay valid however
 * long the change waits in the feed.
 * @module table
 *
 * @author Animesh Kumar Dubey
 */

import { ANY, InvalidInput, MAX_PRICE, categoryName, integer, matches, visible } from './query.js';

/** Rows sorted by (field, id), as one array with binary search. */
export class SortedIndex {
  /** @param {'price'|'rating'} field */
  constructor(field) {
    this.field = field;
    this.rows = [];
  }

  /** @returns {number} the first position whose (field, id) is >= (value, id) */
  lowerBound(value, id = -1) {
    let lo = 0;
    let hi = this.rows.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      const r = this.rows[mid];
      if (r[this.field] < value || (r[this.field] === value && r.id < id)) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  /** @param {object} row */
  add(row) {
    this.rows.splice(this.lowerBound(row[this.field], row.id), 0, row);
  }

  /** @param {object} row a row that is in the index */
  remove(row) {
    this.rows.splice(this.lowerBound(row[this.field], row.id), 1);
  }
}

/**
 * @typedef {object} Change one committed write
 * @property {number} lsn
 * @property {number} at commit time in ms
 * @property {'insert'|'update'|'delete'} op
 * @property {number} id
 * @property {object|null} old the row before the write
 * @property {object|null} new the row after the write
 */

/** The table. */
export class ProductTable {
  /** @param {{now?: () => number}} [o] the clock that stamps each commit */
  constructor({ now = () => 0 } = {}) {
    this.now = now;
    this.rows = new Map();
    this.groups = new Map(); // category or ANY -> { price: SortedIndex, rating: SortedIndex }
    this.lsn = 0;
    this.listeners = [];
    this.nextId = 1;
  }

  /** @param {(change: Change) => void} fn called inside every commit, in LSN order */
  onCommit(fn) {
    this.listeners.push(fn);
  }

  /** @returns {Change} */
  insert({ id = this.nextId, name = `product ${id}`, category, price, rating = 0, stock = 0 }) {
    integer('id', id, 1, Number.MAX_SAFE_INTEGER);
    if (this.rows.has(id)) throw new InvalidInput(`product ${id} already exists`);
    return this.#commit('insert', id, null, checkRow({ id, name, category, price, rating, stock }));
  }

  /** @returns {Change|null} null when there is no such product */
  update(id, patch) {
    const old = this.rows.get(id);
    if (!old) return null;
    const next = { ...old };
    for (const field of ['name', 'category', 'price', 'rating', 'stock']) if (patch[field] !== undefined) next[field] = patch[field];
    return this.#commit('update', id, old, checkRow(next));
  }

  /** @returns {Change|null} null when there is no such product */
  remove(id) {
    const old = this.rows.get(id);
    return old ? this.#commit('delete', id, old, null) : null;
  }

  #commit(op, id, old, row) {
    if (old) for (const g of [old.category, ANY]) for (const ix of Object.values(this.groups.get(g))) ix.remove(old);
    if (row) {
      this.nextId = Math.max(this.nextId, id + 1);
      this.rows.set(id, row);
      for (const g of [row.category, ANY]) {
        if (!this.groups.has(g)) this.groups.set(g, { price: new SortedIndex('price'), rating: new SortedIndex('rating') });
        for (const ix of Object.values(this.groups.get(g))) ix.add(row);
      }
    } else this.rows.delete(id);
    const change = Object.freeze({ lsn: ++this.lsn, at: this.now(), op, id, old, new: row });
    for (const fn of this.listeners) fn(change);
    return change;
  }

  /**
   * Runs a query against the current state.
   * @param {import('./query.js').Query} q
   * @returns {{lsn: number, examined: number, ids: number[], rows: object[]|null, count: number|null}}
   *   `lsn` is the snapshot the answer belongs to, `examined` how many index
   *   entries were walked, `ids` every row the answer depends on: the rows a
   *   count counted, or the page and the rows that OFFSET skipped
   */
  run(q) {
    const group = this.groups.get(q.category ?? ANY);
    const rows = [];
    let examined = 0;
    if (group) {
      const index = q.kind === 'count' ? group.price : group[q.sort];
      const byPrice = index.field === 'price';
      const from = byPrice ? index.lowerBound(q.minPrice) : 0;
      const to = byPrice ? index.lowerBound(q.maxPrice + 1) : index.rows.length;
      const want = q.kind === 'count' ? Infinity : q.offset + q.limit;
      for (let i = q.dir === 1 ? from : to - 1; i >= from && i < to && rows.length < want; i += q.dir) {
        examined++;
        if (matches(q, index.rows[i])) rows.push(index.rows[i]);
      }
    }
    const read = { lsn: this.lsn, examined, ids: rows.map((r) => r.id) };
    if (q.kind === 'count') return { ...read, rows: null, count: rows.length };
    return { ...read, rows: rows.slice(q.offset).map(visible), count: null };
  }
}

/** Validates a row and adds the derived `inStock` column. */
function checkRow(row) {
  if (typeof row.name !== 'string' || row.name.length === 0 || row.name.length > 100) throw new InvalidInput('name must be 1 to 100 characters');
  categoryName(row.category);
  integer('price', row.price, 0, MAX_PRICE);
  integer('rating', row.rating, 0, 500);
  integer('stock', row.stock, 0, 1_000_000);
  return Object.freeze({ id: row.id, name: row.name, category: row.category, price: row.price, rating: row.rating, stock: row.stock, inStock: row.stock > 0 });
}
