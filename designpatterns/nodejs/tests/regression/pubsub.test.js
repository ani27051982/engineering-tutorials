// Regression: fixtures/regression/pubsub.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { PubSubBroker } from '../../microservices/pubsub/pubsub.js';

for (const c of loadFixture('pubsub').cases) {
  test(`pub/sub: ${c.name}`, () => {
    let now = 0;
    const broker = new PubSubBroker({ visibilityTimeoutMs: c.visibility_timeout_ms, now: () => now });
    const run = {
      advance: (ms) => {
        now += ms;
        return null;
      },
      subscribe: (...a) => broker.subscribe(...a) ?? null,
      unsubscribe: (s) => broker.unsubscribe(s),
      publish: (...a) => broker.publish(...a),
      poll: (...a) => broker.poll(...a),
      ack: (...a) => broker.ack(...a),
      pending_count: (s) => broker.pendingCount(s),
    };
    const actual = c.ops.map(([op, ...args]) => {
      try {
        return run[op](...args);
      } catch {
        return ERROR;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
