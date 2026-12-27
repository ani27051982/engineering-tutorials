/**
 * The correctness oracle: is every cached answer still the answer?
 *
 * `slowRun` answers a query by filtering and sorting every row, with no index
 * and no shared code path with `ProductTable.run` except the meaning of the
 * query. `verify` compares each entry the cache would serve as fresh with a
 * new run.
 * @module oracle
 *
 * @author Animesh Kumar Dubey
 */

import { comparePosition, matches, visible } from './query.js';

/**
 * @param {Iterable<object>} rows every row of the table
 * @param {import('./query.js').Query} q
 * @returns {{rows: object[]|null, count: number|null}}
 */
export function slowRun(rows, q) {
  const found = [...rows].filter((r) => matches(q, r));
  if (q.kind === 'count') return { rows: null, count: found.length };
  return { rows: found.sort((a, b) => comparePosition(q, a, b)).slice(q.offset, q.offset + q.limit).map(visible), count: null };
}

/** One answer as text, so two answers can be compared. */
export function answerText({ rows, count }) {
  return JSON.stringify(rows ?? count);
}

/**
 * @param {import('./query-cache.js').QueryCache} cache
 * @returns {{checked: number, wrong: string[]}} keys whose fresh-looking entry differs from the table
 */
export function verify(cache) {
  const wrong = [];
  let checked = 0;
  for (const entry of cache.entries.values()) {
    const q = entry.query;
    // Skip what the cache itself would not serve as fresh: stale entries, entries past their TTL and keys of an old group version.
    if (entry.staleSince !== null || cache.isExpired(entry) || cache.strategy.keyOf(q) !== entry.key) continue;
    checked++;
    const have = answerText({ rows: entry.rows && entry.rows.slice(0, q.limit), count: entry.count });
    if (have !== answerText(slowRun(cache.db.table.rows.values(), q))) wrong.push(q.key);
  }
  return { checked, wrong };
}
