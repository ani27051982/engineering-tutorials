// Regression: fixtures/regression/databaseperservice.json (operation scripts).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { CustomerService, OrderService } from '../../microservices/databaseperservice/database-per-service.js';

/** Applies `ops` to a fresh pair of services; a thrown error becomes "error". */
function run(ops) {
  const customers = new CustomerService();
  const orders = new OrderService(customers);
  const table = {
    register_customer: (id, limit) => { customers.registerCustomer(id, limit); return null; },
    place_order: (o, c, amount) => { orders.placeOrder(o, c, amount); return null; },
    cancel_order: (o) => { orders.cancelOrder(o); return null; },
    order_status: (o) => orders.orderStatus(o),
    available_credit: (c) => customers.availableCredit(c),
    reserve_credit: (c, o, amount) => { customers.reserveCredit(c, o, amount); return null; },
    release_credit: (c, o) => customers.releaseCredit(c, o),
  };
  return ops.map(([op, ...args]) => {
    try {
      return table[op](...args);
    } catch {
      return ERROR;
    }
  });
}

for (const c of loadFixture('databaseperservice').cases) {
  test(`databaseperservice: ${c.name}`, () => {
    assert.deepEqual(run(c.ops), c.expected);
  });
}
