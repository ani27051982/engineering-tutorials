// Regression: fixtures/regression/observer.json
//
// Subscribers are identified by name in the fixture, so each name maps to one
// RecordingSubscriber object (identity is what the bus compares).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { EventBus, RecordingSubscriber } from '../../behavioral/observer/event-bus.js';

for (const c of loadFixture('observer').cases) {
  test(`observer: ${c.name}`, () => {
    const bus = new EventBus();
    const log = [];
    const byName = new Map();
    const subscriber = (name) => {
      if (!byName.has(name)) byName.set(name, new RecordingSubscriber(name, log));
      return byName.get(name);
    };
    for (const [op, a, b] of c.ops) {
      if (op === 'subscribe') bus.subscribe(subscriber(a), b);
      else if (op === 'unsubscribe') bus.unsubscribe(subscriber(a), b);
      else if (op === 'publish') bus.publish(a, b);
      else throw new Error(`unknown op ${op}`);
    }
    assert.deepEqual(log, c.expected);
  });
}
