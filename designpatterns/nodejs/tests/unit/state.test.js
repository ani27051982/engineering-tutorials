// Unit tests: behavioral/state
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Order, InvalidTransitionError, STATES } from '../../behavioral/state/order-state.js';

test('happy path NEW -> PAID -> SHIPPED -> DELIVERED', () => {
  const order = new Order('o1');
  assert.equal(order.state, 'NEW');
  assert.equal(order.pay(), 'PAID');
  assert.equal(order.ship(), 'SHIPPED');
  assert.equal(order.deliver(), 'DELIVERED');
  assert.deepEqual(order.history, ['NEW', 'PAID', 'SHIPPED', 'DELIVERED']);
});

test('cancel is allowed from NEW and PAID', () => {
  assert.equal(new Order('a').cancel(), 'CANCELLED');
  const paid = new Order('b');
  paid.pay();
  assert.equal(paid.cancel(), 'CANCELLED');
});

test('invalid events throw and leave the state unchanged', () => {
  const order = new Order('o1');
  assert.throws(() => order.ship(), InvalidTransitionError);
  assert.equal(order.state, 'NEW');
  order.pay();
  order.ship();
  assert.throws(() => order.cancel(), InvalidTransitionError);
  assert.equal(order.state, 'SHIPPED');
});

test('terminal states reject everything', () => {
  const order = new Order('o1');
  order.cancel();
  for (const event of ['pay', 'ship', 'deliver', 'cancel']) {
    assert.throws(() => order.apply(event), InvalidTransitionError);
  }
  assert.equal(STATES.CANCELLED.isTerminal, true);
  assert.equal(STATES.NEW.isTerminal, false);
});

test('unknown event names are rejected', () => {
  assert.throws(() => new Order('o').apply('refund'), InvalidTransitionError);
  assert.throws(() => new Order('o').apply('constructor'), InvalidTransitionError);
});

test('snapshot/restore round-trips the state', () => {
  const order = new Order('o1');
  const token = order.snapshot();
  order.pay();
  order.restore(token);
  assert.equal(order.state, 'NEW');
  assert.throws(() => order.restore('LOST'), RangeError);
});
