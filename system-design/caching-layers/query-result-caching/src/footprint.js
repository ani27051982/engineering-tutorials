/**
 * What a cached result depends on.
 *
 * Remembering the rows that came back is not enough: a result also depends
 * on the rows that did NOT come back. The footprint is the query's own
 * predicate plus, for a page, how far the query read:
 *
 *   boundary  the last row of a full page. Rows after it can change freely.
 *             null means the query reached the end of the range, so any new
 *             row that matches belongs in the answer.
 *   first     the first row of a page with an OFFSET. A row that stays in
 *             front of it does not move the page.
 *
 * `affects` decides whether one committed change can alter one cached
 * result. It must look at both images of the row: the old one to see a row
 * leave, the new one to see a row arrive.
 * @module footprint
 *
 * @author Animesh Kumar Dubey
 */

import { MAX_PRICE, comparePosition, matches, sameVisible } from './query.js';

/**
 * @typedef {object} Footprint
 * @property {object|null} boundary
 * @property {object|null} first
 * @property {number} lo lowest price that can matter
 * @property {number} hi highest price that can matter
 */

/**
 * @param {import('./query.js').Query} q the query as it ran (its limit is how many rows were asked for)
 * @param {object[]|null} rows the rows it returned; null for a count
 * @returns {Footprint}
 */
export function footprintOf(q, rows) {
  let { minPrice: lo, maxPrice: hi } = q;
  if (rows === null) return { boundary: null, first: null, lo, hi };
  const boundary = rows.length === q.limit ? rows[rows.length - 1] : null;
  // "The 10 cheapest" depends only on prices up to the 10th one, so the
  // indexed range shrinks from the whole category to that part.
  if (boundary && q.sort === 'price') {
    if (q.dir === 1) hi = boundary.price;
    else lo = boundary.price;
  }
  return { boundary, first: q.offset > 0 && rows.length > 0 ? rows[0] : null, lo, hi };
}

/**
 * @param {import('./query.js').Query} q
 * @param {Footprint} f
 * @param {import('./table.js').Change} change
 * @returns {boolean} false only when the cached answer is certainly still right
 */
export function affects(q, f, change) {
  const old = change.old && matches(q, change.old) ? change.old : null;
  const now = change.new && matches(q, change.new) ? change.new : null;
  if (!old && !now) return false;
  // A count moves only when a row enters or leaves the predicate.
  if (q.kind === 'count') return !old || !now;
  if (old && now && sameVisible(old, now)) return false;
  const inReach = (row) => row !== null && (f.boundary === null || comparePosition(q, row, f.boundary) <= 0);
  if (!inReach(old) && !inReach(now)) return false;
  const inFront = (row) => row !== null && f.first !== null && comparePosition(q, row, f.first) < 0;
  return !(inFront(old) && inFront(now)); // reordering the rows before the page leaves the page alone
}

/** How wide a footprint is, as a share of the price domain (for `explain`). */
export function selectivity(f) {
  return (f.hi - f.lo + 1) / (MAX_PRICE + 1);
}
