/**
 * A small real HTTP load run (port 0, 8 clients, 300 orders) through the
 * whole system. It checks correctness only, never speed: every POST and
 * read-your-own-write GET answers as expected, every order finishes, the
 * flows rebuilt from logs have unbroken causation chains, analytics and
 * its replay agree, and the counters in /metrics add up.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('8 concurrent clients, 300 orders: every flow completes and every counter adds up', async () => {
  const r = await httpLoad({ clients: 8, orders: 300, seed: 5, flowsToCheck: 60 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.orders, 300);
  assert.equal(r.requests, 600);
  assert.equal(r.delivered + r.cancelled, 300);
  assert.equal(r.eventsPublished, r.delivered * 6 + r.cancelled * 3);
  assert.equal(r.flowsChecked, 60);
  const reads = Object.values(r.readSources).reduce((a, b) => a + b, 0);
  assert.equal(reads, 300, 'every read-your-own-write GET answered from one of the sources');
});
