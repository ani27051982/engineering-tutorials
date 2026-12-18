/**
 * A small real HTTP load run (the same code as `make load-test` part b):
 * every order charged exactly once, throttles answered 429, /metrics adds up.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { httpLoad } from '../../scripts/http-load.js';

describe('real HTTP load', () => {
  it('keeps every correctness property under 8 concurrent clients', async () => {
    const r = await httpLoad({ clients: 8, requests: 800, seed: 21 });
    assert.deepEqual(r.problems, []);
    assert.ok(r.repeats > 0, 'some orders were POSTed twice');
    assert.equal(r.charges, r.orders);
    assert.ok(r.coldStarts > 0);
    assert.equal(r.workflow, 'SUCCEEDED');
  });
});
