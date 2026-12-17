/**
 * A small real HTTP load run (port 0, 8 clients, 600 requests) through
 * the whole stack. It checks correctness only, never speed: no errors,
 * every answer as expected, no private answer leaked to another user,
 * and the tier counters in /metrics add up.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('8 concurrent clients, 600 requests, a purge halfway: every answer correct, tiers add up', async () => {
  const r = await httpLoad({ clients: 8, requests: 600, seed: 5 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.requests, 600);
  assert.ok(r.personalAnswersChecked > 20);
  assert.ok(r.originRequests < r.requests / 2, `the CDN absorbed most requests (origin saw ${r.originRequests})`);
  assert.ok(r.originRequests <= r.shieldRequests);
});
