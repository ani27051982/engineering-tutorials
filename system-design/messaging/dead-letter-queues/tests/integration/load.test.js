/**
 * A small real HTTP load run (port 0, 8 clients, 300 orders, 900
 * messages) through the whole pipeline, with poison, business rejections
 * and transient 503s mixed in, then a redrive. It checks correctness
 * only, never speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('8 concurrent clients, 300 orders: every order ends where it should, in order, and every counter adds up', async () => {
  const r = await httpLoad({ clients: 8, orders: 300 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.posts, 900);
  assert.equal(r.poison, 3);
  assert.equal(r.oos, 3);
  assert.equal(r.good, 294);
  assert.ok(r.transientBlips > 0);
});
