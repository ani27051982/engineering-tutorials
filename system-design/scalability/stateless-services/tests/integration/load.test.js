/**
 * A small version of the real HTTP load run (scripts/http-load.js): many
 * concurrent shoppers while the fleet scales 4 -> 7 -> 2, then the same
 * traffic against the stateful version. Only correctness is checked,
 * never speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('concurrent shoppers through scale-out and scale-in: all 200, own writes seen, no refused requests', { timeout: 60_000 }, async () => {
  const r = await httpLoad({ clients: 8, users: 150, statefulUsers: 40 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.users, 150);
  assert.equal(r.staleViews, 0);
  assert.equal(r.badCheckouts, 0);
  assert.ok(r.instancesSeen >= 7, 'every instance of the scaled-out fleet served traffic');
  assert.ok(r.stateful.unauthorizedPct > 10, 'the stateful version answers 401 on sessions it never saw');
});
