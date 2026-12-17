// Unit tests: microservices/apicomposition
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiComposer, CompositionError, OrderDetailsComposer } from '../../microservices/apicomposition/api-composition.js';

function services({ usersDown = false, ordersDown = false, recsDown = false, skus = ['lamp'] } = {}) {
  const calls = [];
  const users = {
    async getUser(id) {
      calls.push('users');
      if (usersDown) throw new Error('users timed out');
      return { id, name: 'Ada' };
    },
  };
  const orders = {
    getOrder(id) {
      // synchronous on purpose: the composer must accept both kinds
      calls.push('orders');
      if (ordersDown || id !== 'o-1') throw new Error(`order ${id} not found`);
      return { id: 'o-1', userId: 'u-1', items: [{ sku: 'book', quantity: 2, unitPriceCents: 1500 }, { sku: 'pen', quantity: 1, unitPriceCents: 250 }] };
    },
  };
  const recommendations = {
    async recommend() {
      calls.push('recommendations');
      if (recsDown) throw new Error('recommendations down');
      return skus;
    },
  };
  return { calls, composer: new OrderDetailsComposer(users, orders, recommendations) };
}

test('composes all three parts', async () => {
  const d = await services().composer.getOrderDetails('u-1', 'o-1');
  assert.deepEqual(
    { orderId: d.orderId, userName: d.userName, totalCents: d.totalCents, itemCount: d.itemCount, recommendations: d.recommendations, errors: d.errors },
    { orderId: 'o-1', userName: 'Ada', totalCents: 3250, itemCount: 3, recommendations: ['lamp'], errors: [] },
  );
  assert.deepEqual(d.items.map((l) => l.sku), ['book', 'pen']);
});

test('an optional failure gives a partial response', async () => {
  const d = await services({ recsDown: true }).composer.getOrderDetails('u-1', 'o-1');
  assert.equal(d.recommendations, null);
  assert.deepEqual(d.errors, ['recommendations']);
  assert.equal(d.totalCents, 3250);
});

test('a required failure rejects, but every part is still called', async () => {
  const { calls, composer } = services({ usersDown: true, ordersDown: true });
  await assert.rejects(composer.getOrderDetails('u-1', 'o-1'), (err) => {
    assert.ok(err instanceof CompositionError);
    assert.equal(err.part, 'user'); // first failed required part
    assert.equal(err.cause.message, 'users timed out');
    return true;
  });
  assert.deepEqual(calls, ['users', 'orders', 'recommendations']);
});

test('an unknown order is a required failure', async () => {
  await assert.rejects(services().composer.getOrderDetails('u-1', 'o-404'), { name: 'CompositionError', part: 'order' });
});

test('empty recommendations are a success', async () => {
  const d = await services({ skus: [] }).composer.getOrderDetails('u-1', 'o-1');
  assert.deepEqual(d.recommendations, []);
  assert.deepEqual(d.errors, []);
});

test('generic composer keeps part order and failure messages', async () => {
  const { values, errors } = await new ApiComposer()
    .addPart('a', true, () => 1)
    .addPart('b', false, () => {
      throw new Error('b broke');
    })
    .addPart('c', false, async () => 3)
    .compose();
  assert.deepEqual([...values.entries()], [['a', 1], ['c', 3]]);
  assert.deepEqual(errors, [{ part: 'b', message: 'b broke' }]);
});

test('parts run concurrently: total time is the slowest part, not the sum', async () => {
  // Each part resolves only after every part has started, which would deadlock a sequential composer.
  let started = 0;
  let release;
  const allStarted = new Promise((resolve) => (release = resolve));
  const part = (v) => async () => {
    started += 1;
    if (started === 3) release();
    await allStarted;
    return v;
  };
  const { values } = await new ApiComposer().addPart('x', true, part(1)).addPart('y', true, part(2)).addPart('z', true, part(3)).compose();
  assert.deepEqual([...values.values()], [1, 2, 3]);
});

test('duplicate part names are rejected and an empty composer is empty', async () => {
  const composer = new ApiComposer().addPart('a', true, () => 1);
  assert.throws(() => composer.addPart('a', false, () => 2), /duplicate/);
  const { values, errors } = await new ApiComposer().compose();
  assert.equal(values.size, 0);
  assert.deepEqual(errors, []);
});
