// Unit tests: microservices/bulkhead
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Admission, Bulkhead, BulkheadFullError, BulkheadRegistry } from '../../microservices/bulkhead/bulkhead.js';

test('slots fill, then the queue, then calls are rejected', () => {
  const b = new Bulkhead('payments', 2, 1);
  assert.deepEqual(['a', 'b', 'c', 'd'].map((id) => b.acquire(id)), ['active', 'active', 'queued', 'rejected']);
  assert.deepEqual([b.activeCount, b.queuedCount, b.rejectedCount, b.isSaturated], [2, 1, 1, true]);
});

test('release hands the slot to the oldest queued call', () => {
  const b = new Bulkhead('payments', 1, 3);
  ['a', 'b', 'c'].forEach((id) => b.acquire(id));
  assert.equal(b.release('a'), 'b');
  assert.equal(b.release('b'), 'c');
  assert.equal(b.release('c'), null);
  assert.deepEqual([b.activeCount, b.isSaturated], [0, false]);
});

test('execute holds a slot until the promise settles, and always releases it', async () => {
  const b = new Bulkhead('catalog', 1, 0);
  let finish;
  const slow = b.execute(() => new Promise((resolve) => (finish = resolve)));
  assert.equal(b.activeCount, 1);
  await assert.rejects(b.execute(() => 'second'), BulkheadFullError);
  finish('done');
  assert.equal(await slow, 'done');
  await assert.rejects(b.execute(() => { throw new Error('boom'); }), /boom/);
  assert.equal(b.activeCount, 0);
});

test('execute rejects when full without running and without queueing', async () => {
  const b = new Bulkhead('payments', 1, 5);
  b.acquire('slow-call');
  let ran = false;
  const err = await b.execute(() => (ran = true)).catch((e) => e);
  assert.ok(err instanceof BulkheadFullError);
  assert.equal(err.bulkhead, 'payments');
  assert.equal(err.statusCode, 503);
  assert.equal(ran, false);
  assert.deepEqual([b.queuedCount, b.rejectedCount], [0, 1]);
});

test('the registry isolates dependencies', () => {
  const registry = new BulkheadRegistry();
  const payments = registry.register('payments', 1, 0);
  const catalog = registry.register('catalog', 1, 0);
  payments.acquire('p1');
  assert.equal(payments.acquire('p2'), Admission.REJECTED);
  assert.equal(catalog.acquire('c1'), Admission.ACTIVE);
  assert.equal(registry.get('payments'), payments);
  assert.deepEqual(registry.names(), ['catalog', 'payments']);
});

test('invalid limits, duplicate ids, bad releases and unknown names fail', () => {
  assert.throws(() => new Bulkhead('x', 0, 1), RangeError);
  assert.throws(() => new Bulkhead('x', 1, -1), RangeError);
  const b = new Bulkhead('payments', 1, 1);
  b.acquire('a');
  b.acquire('b');
  assert.throws(() => b.acquire('a'));
  assert.throws(() => b.acquire('b'));
  assert.throws(() => b.release('b'));
  assert.throws(() => b.release('nobody'));
  const registry = new BulkheadRegistry();
  registry.register('payments', 1, 0);
  assert.throws(() => registry.register('payments', 2, 0));
  assert.throws(() => registry.get('shipping'));
});
