/**
 * Random histories of the whole system. See tests/shared/history.js for what is checked after every change.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { runHistory } from '../shared/history.js';

it('40 random histories: one owner, room for everybody, copies apart, no write lost or doubled, and the plan ends', async () => {
  const sum = {};
  for (let seed = 1; seed <= 40; seed++) {
    const did = await runHistory(seed).catch((err) => {
      throw new Error(`seed ${seed}: ${err.message}`, { cause: err });
    });
    for (const [what, n] of Object.entries(did)) sum[what] = (sum[what] ?? 0) + n;
  }
  // A history in which nothing happens proves nothing.
  for (const what of ['moves', 'splits', 'calledOff', 'deaths', 'naps', 'crashes', 'stale', 'refused', 'arrivals', 'departures', 'roundsToEnd']) assert.ok(sum[what] > 0, `${what} never happened`);
  assert.ok(sum.invoices > 10_000);
});
