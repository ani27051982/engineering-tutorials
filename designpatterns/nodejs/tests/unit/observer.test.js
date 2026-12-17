// Unit tests: behavioral/observer
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventBus, RecordingSubscriber } from '../../behavioral/observer/event-bus.js';

test('delivers to subscribers in subscription order', () => {
  const bus = new EventBus();
  const log = [];
  bus.subscribe(new RecordingSubscriber('a', log), 't');
  bus.subscribe(new RecordingSubscriber('b', log), 't');
  assert.equal(bus.publish('t', 'm'), 2);
  assert.deepEqual(log, ['a:m', 'b:m']);
});

test('duplicate subscribe is ignored', () => {
  const bus = new EventBus();
  const log = [];
  const a = new RecordingSubscriber('a', log);
  assert.equal(bus.subscribe(a, 't'), true);
  assert.equal(bus.subscribe(a, 't'), false);
  bus.publish('t', 'x');
  assert.deepEqual(log, ['a:x']);
});

test('unsubscribe stops delivery; unknown unsubscribe is a no-op', () => {
  const bus = new EventBus();
  const log = [];
  const a = new RecordingSubscriber('a', log);
  bus.subscribe(a, 't');
  assert.equal(bus.unsubscribe(a, 't'), true);
  assert.equal(bus.unsubscribe(a, 't'), false);
  assert.equal(bus.unsubscribe(a, 'other'), false);
  assert.equal(bus.publish('t', 'x'), 0);
  assert.deepEqual(log, []);
});

test('topics are isolated', () => {
  const bus = new EventBus();
  const log = [];
  bus.subscribe(new RecordingSubscriber('a', log), 'x');
  bus.publish('y', 'm');
  assert.deepEqual(log, []);
  assert.equal(bus.subscriberCount('x'), 1);
  assert.equal(bus.subscriberCount('y'), 0);
});

test('a failing subscriber does not starve the others', () => {
  const bus = new EventBus();
  const log = [];
  bus.subscribe({ name: 'bad', update: () => { throw new Error('boom'); } }, 't');
  bus.subscribe(new RecordingSubscriber('good', log), 't');
  assert.throws(() => bus.publish('t', 'm'), AggregateError);
  assert.deepEqual(log, ['good:m']);
});

test('subscriber without update() is rejected', () => {
  assert.throws(() => new EventBus().subscribe({}, 't'), TypeError);
});
