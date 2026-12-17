// Unit tests: microservices/pubsub
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  PubSubBroker,
  topicMatches,
  InvalidTopicError,
  UnknownSubscriptionError,
  DuplicateSubscriptionError,
} from '../../microservices/pubsub/pubsub.js';

function setup() {
  const clock = { t: 0 };
  return { clock, broker: new PubSubBroker({ visibilityTimeoutMs: 1000, now: () => clock.t }) };
}

test('topic matching: * is exactly one segment', () => {
  assert.equal(topicMatches('orders.created', 'orders.created'), true);
  assert.equal(topicMatches('orders.*', 'orders.created'), true);
  assert.equal(topicMatches('orders.*', 'orders'), false);
  assert.equal(topicMatches('orders.*', 'orders.created.eu'), false);
  assert.equal(topicMatches('*.created', 'payments.created'), true);
  assert.equal(topicMatches('orders.created', 'orders.cancelled'), false);
});

test('each subscription gets its own copy', () => {
  const { broker } = setup();
  broker.subscribe('billing', 'orders.created');
  broker.subscribe('email', 'orders.*');
  assert.equal(broker.publish('orders.created', 'o-1'), 'm1');
  assert.deepEqual(broker.poll('billing', 5).map((m) => m.payload), ['o-1']);
  assert.equal(broker.ack('billing', 'm1'), true);
  assert.equal(broker.pendingCount('billing'), 0);
  assert.equal(broker.pendingCount('email'), 1);
});

test('a message without subscribers is dropped', () => {
  const { broker } = setup();
  assert.equal(broker.publish('nobody.listens', 'x'), 'm1');
  broker.subscribe('late', 'nobody.listens');
  assert.deepEqual(broker.poll('late', 5), []);
});

test('an unacked message comes back after the visibility timeout', () => {
  const { clock, broker } = setup();
  broker.subscribe('s', 't');
  broker.publish('t', 'x');
  assert.equal(broker.poll('s', 1)[0].attempt, 1);
  clock.t = 999;
  assert.deepEqual(broker.poll('s', 1), []);
  clock.t = 1000;
  assert.deepEqual(broker.poll('s', 1), [{ id: 'm1', topic: 't', payload: 'x', attempt: 2 }]);
});

test('only delivered messages can be acknowledged', () => {
  const { broker } = setup();
  broker.subscribe('s', 't');
  broker.publish('t', 'x');
  assert.equal(broker.ack('s', 'm1'), false); // never delivered
  broker.poll('s', 1);
  assert.equal(broker.ack('s', 'm1'), true);
  assert.equal(broker.ack('s', 'm1'), false); // already acknowledged
  assert.equal(broker.ack('s', 'm42'), false);
});

test('poll takes the oldest first and respects max', () => {
  const { broker } = setup();
  broker.subscribe('s', 'jobs.*');
  for (const n of ['a', 'b', 'c']) broker.publish(`jobs.${n}`, n);
  assert.deepEqual(broker.poll('s', 2).map((m) => m.payload), ['a', 'b']);
  assert.deepEqual(broker.poll('s', 2).map((m) => m.payload), ['c']);
  assert.deepEqual(broker.poll('s', 2), []);
});

test('invalid patterns and topics are rejected', () => {
  const { broker } = setup();
  for (const bad of ['', 'orders.', '.orders', 'orders..created', 'orders.cr*', 'or*ders']) {
    assert.throws(() => broker.subscribe('s', bad), InvalidTopicError, bad);
  }
  for (const bad of ['', 'orders.*', '*', 'a..b']) {
    assert.throws(() => broker.publish(bad, 'x'), InvalidTopicError, bad);
  }
});

test('subscription errors', () => {
  const { broker } = setup();
  broker.subscribe('s', 't');
  assert.throws(() => broker.subscribe('s', 'u'), DuplicateSubscriptionError);
  assert.throws(() => broker.poll('s', 0), RangeError);
  assert.throws(() => broker.poll('x', 1), UnknownSubscriptionError);
  assert.throws(() => broker.ack('x', 'm1'), UnknownSubscriptionError);
  assert.throws(() => broker.pendingCount('x'), UnknownSubscriptionError);
  assert.equal(broker.unsubscribe('s'), true);
  assert.equal(broker.unsubscribe('s'), false);
  assert.throws(() => new PubSubBroker({ visibilityTimeoutMs: 0 }), RangeError);
});
