// Regression: fixtures/regression/apicomposition.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { OrderDetailsComposer, CompositionError } from '../../microservices/apicomposition/api-composition.js';

const fixture = loadFixture('apicomposition');
const data = fixture.downstream;

/**
 * All three downstream services backed by the fixture data; `failing` ones
 * throw, and so does a missing record.
 * @param {string[]} failing
 */
function fixtureServices(failing) {
  const lookup = (service, table, key) => {
    if (failing.includes(service) || !(key in data[table])) throw new Error(`${service}: ${key} unavailable`);
    return data[table][key];
  };
  return {
    getUser: async (id) => ({ id, name: lookup('users', 'users', id).name }),
    getOrder: async (id) => {
      const raw = lookup('orders', 'orders', id);
      return { id, userId: raw.user_id, items: raw.items.map(([sku, quantity, unitPriceCents]) => ({ sku, quantity, unitPriceCents })) };
    },
    recommend: async (id) => [...lookup('recommendations', 'recommendations', id)],
  };
}

for (const c of fixture.cases) {
  test(`api composition: ${c.name}`, async () => {
    const s = fixtureServices(c.failing);
    let actual;
    try {
      const d = await new OrderDetailsComposer(s, s, s).getOrderDetails(c.user_id, c.order_id);
      actual = {
        order_id: d.orderId,
        user_name: d.userName,
        total_cents: d.totalCents,
        item_count: d.itemCount,
        recommendations: d.recommendations,
        errors: d.errors,
      };
    } catch (err) {
      assert.ok(err instanceof CompositionError);
      actual = ERROR;
    }
    assert.deepEqual(actual, c.expected);
  });
}
