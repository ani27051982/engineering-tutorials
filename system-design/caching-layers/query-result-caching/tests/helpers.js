/**
 * Test helpers: a small shop behind a cache on a virtual clock.
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler } from '../src/clock.js';
import { Database } from '../src/database.js';
import { ChangeFeed } from '../src/feed.js';
import { normaliseQuery } from '../src/query.js';
import { QueryCache } from '../src/query-cache.js';
import { RangeTags } from '../src/strategies.js';
import { ProductTable } from '../src/table.js';

/** Eight shoes at 10.00, 20.00 ... 80.00, all in stock, ratings falling from 480. */
export const SHOES = Array.from({ length: 8 }, (_, i) => ({ id: i + 1, category: 'shoes', price: 1000 * (i + 1), rating: 480 - 10 * i, stock: 5 }));

/** A normalised query on shoes. */
export const shoes = (o = {}) => normaliseQuery({ category: 'shoes', ...o });

/** The ids on a page. */
export const ids = (answer) => answer.rows.map((r) => r.id);

/**
 * Table, database, feed and cache on one virtual clock.
 * @param {object} [o] QueryCache options plus `products`, `feedDelayMs`, `database`
 */
export function world({ strategy = new RangeTags(), products = SHOES, feedDelayMs = 5, database = {}, ...cacheOptions } = {}) {
  const timers = new VirtualScheduler();
  const table = new ProductTable({ now: () => timers.now() });
  for (const p of products) table.insert(p);
  const db = new Database({ table, timers, baseMs: 10, perRowMs: 0, ...database });
  const cache = new QueryCache({ db, strategy, timers, ...cacheOptions });
  const feed = new ChangeFeed({ table, timers, deliver: (c) => cache.apply(c), delayMs: feedDelayMs });
  return {
    timers, table, db, cache, feed,
    /** Runs the clock to `ms` (if given), then reads and lets everything settle. */
    async read(q, { at, ...options } = {}) {
      if (at !== undefined) await timers.run(at);
      return timers.settle(() => cache.read(q, options));
    },
    /** Lets the feed deliver everything. */
    settle: () => timers.run(),
  };
}
