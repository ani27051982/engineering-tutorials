// Regression: fixtures/regression/state.json ("error" = invalid transition)
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { Order, InvalidTransitionError } from '../../behavioral/state/order-state.js';

const fixture = loadFixture('state');

for (const c of fixture.cases) {
  test(`state: ${c.name}`, () => {
    const order = new Order('fixture');
    assert.equal(order.state, fixture.initial_state);
    const actual = c.events.map((event) => {
      const before = order.state;
      try {
        return order.apply(event);
      } catch (err) {
        assert.ok(err instanceof InvalidTransitionError);
        assert.equal(order.state, before, 'state must be unchanged after an error');
        return ERROR;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
