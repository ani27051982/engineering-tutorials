/**
 * A small real HTTP load run (port 0, 9 users, 12 devices, 6 messages per
 * device, a gateway crash in the middle) with real devices and real
 * crypto. It checks correctness only, never speed.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

it('every message reaches every other device of every member exactly once, in order, never stored or logged in plaintext', async () => {
  const r = await httpLoad({ users: 9, perDevice: 6 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.devices, 12);
  assert.equal(r.messages, 72);
  assert.equal(r.deliveries, r.expected);
  assert.equal(r.duplicates, 0);
  assert.equal(r.outOfOrder, 0);
  assert.equal(r.plaintextWrites, 0);
  assert.equal(r.logsWithPlaintext, 0);
  assert.ok(r.inboxWritesChecked >= 72);
  assert.equal(r.crashed, true);
});
