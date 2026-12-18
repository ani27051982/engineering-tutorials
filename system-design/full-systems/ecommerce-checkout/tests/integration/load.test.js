/**
 * A small version of the real HTTP load run (scripts/http-load.js):
 * faults on processor A, double clicks, resent starts and a flash rush,
 * then the invariants. It checks correctness, never speed.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('a short real HTTP run: nothing oversold, one order per shopper, every authorization captured or voided', async () => {
  const r = await httpLoad({ shoppers: 80, flashShoppers: 200, concurrency: 16, seed: 3 });
  assert.deepEqual(r.problems, []);
  assert.ok(r.orders > 0);
  assert.equal(r.oversold, 0);
  assert.equal(r.openAuths, 0);
  assert.equal(r.heldUnits, 0);
});
