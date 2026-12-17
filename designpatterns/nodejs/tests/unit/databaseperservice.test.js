// Unit tests: microservices/databaseperservice
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CreditLimitExceededError, CustomerService, OrderService, OrderStatus, SharedDatabase,
  SharedDatabaseOrderService, UnknownCustomerError, UnknownOrderError,
} from '../../microservices/databaseperservice/database-per-service.js';

function setup(limit = 10000) {
  const customers = new CustomerService();
  customers.registerCustomer('c1', limit);
  return { customers, orders: new OrderService(customers) };
}

test('placing an order reserves credit through the customer API', () => {
  const { customers, orders } = setup();
  const order = orders.placeOrder('o1', 'c1', 6000);
  assert.deepEqual(order, { orderId: 'o1', customerId: 'c1', amountCents: 6000, status: OrderStatus.PLACED });
  assert.equal(customers.availableCredit('c1'), 4000);
  assert.equal(orders.orderStatus('o1'), 'PLACED');
});

test('reserving exactly the available credit is allowed', () => {
  const { customers, orders } = setup(5000);
  orders.placeOrder('o1', 'c1', 5000);
  assert.equal(customers.availableCredit('c1'), 0);
});

test('exceeding the credit limit stores nothing', () => {
  const { customers, orders } = setup(5000);
  assert.throws(() => orders.placeOrder('o1', 'c1', 5001), CreditLimitExceededError);
  assert.equal(orders.getOrder('o1'), undefined);
  assert.equal(customers.availableCredit('c1'), 5000);
});

test('an unknown customer is rejected everywhere', () => {
  const { customers, orders } = setup();
  assert.throws(() => orders.placeOrder('o1', 'ghost', 100), UnknownCustomerError);
  assert.throws(() => customers.availableCredit('ghost'), UnknownCustomerError);
  assert.throws(() => customers.reserveCredit('ghost', 'o1', 1), UnknownCustomerError);
  assert.throws(() => customers.releaseCredit('ghost', 'o1'), UnknownCustomerError);
  assert.equal(orders.getOrder('o1'), undefined);
});

test('cancelling releases the credit and cannot be repeated', () => {
  const { customers, orders } = setup();
  orders.placeOrder('o1', 'c1', 3000);
  orders.cancelOrder('o1');
  assert.equal(orders.orderStatus('o1'), OrderStatus.CANCELLED);
  assert.equal(customers.availableCredit('c1'), 10000);
  assert.throws(() => orders.cancelOrder('o1'), /CANCELLED/);
  assert.throws(() => orders.cancelOrder('o9'), UnknownOrderError);
  assert.throws(() => orders.orderStatus('o9'), UnknownOrderError);
});

test('non-positive amounts are rejected', () => {
  const { orders, customers } = setup();
  for (const amount of [0, -1]) {
    assert.throws(() => orders.placeOrder('o1', 'c1', amount), RangeError);
    assert.throws(() => customers.reserveCredit('c1', 'r1', amount), RangeError);
  }
});

test('order ids are unique even after a cancel', () => {
  const { orders } = setup();
  orders.placeOrder('o1', 'c1', 100);
  orders.cancelOrder('o1');
  assert.throws(() => orders.placeOrder('o1', 'c1', 100), RangeError);
});

test('customer registration rules', () => {
  const customers = new CustomerService();
  assert.throws(() => customers.registerCustomer('c1', -1), RangeError);
  customers.registerCustomer('c1', 0); // a zero limit is allowed
  assert.throws(() => customers.registerCustomer('c1', 100), RangeError);
  assert.throws(() => customers.reserveCredit('c1', 'o1', 1), CreditLimitExceededError);
});

test('a reservation id cannot be reused until it is released', () => {
  const { customers } = setup(1000);
  customers.reserveCredit('c1', 'r1', 100);
  assert.throws(() => customers.reserveCredit('c1', 'r1', 100), RangeError);
  assert.equal(customers.releaseCredit('c1', 'r1'), true);
  customers.reserveCredit('c1', 'r1', 100);
  assert.equal(customers.availableCredit('c1'), 900);
});

test('the customer store is private: no property exposes it', () => {
  const { customers } = setup();
  assert.deepEqual(Object.keys(customers), []);
});

test('a shared database lets the order service over-commit a customer', () => {
  const db = new SharedDatabase();
  db.customers.set('c1', { creditLimitCents: 10000, reservedCents: 0 });
  const orders = new SharedDatabaseOrderService(db);
  orders.placeOrder('o1', 'c1', 6000);
  orders.placeOrder('o2', 'c1', 6000);
  assert.equal(db.overCommitted('c1'), true);
  assert.throws(() => orders.placeOrder('o3', 'c1', 10001), CreditLimitExceededError);
});
