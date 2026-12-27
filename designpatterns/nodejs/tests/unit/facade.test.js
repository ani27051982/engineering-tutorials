// Unit tests: structural/facade
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  OrderFacade,
  Inventory,
  PaymentService,
  ShippingService,
  OrderFailedError,
  OutOfStockError,
  PaymentDeclinedError,
} from '../../structural/facade/order-facade.js';

function setup({ stock = { A1: 5 }, declined = [] } = {}) {
  const inventory = new Inventory(stock);
  const payment = new PaymentService({ declinedCustomers: declined });
  const shipping = new ShippingService();
  return { inventory, payment, shipping, facade: new OrderFacade(inventory, payment, shipping) };
}

const order = { customerId: 'c1', sku: 'A1', quantity: 2, unitPriceCents: 1250, address: '1 Main St' };

test('happy path coordinates all three subsystems', () => {
  const { facade, inventory, payment, shipping } = setup();
  const receipt = facade.placeOrder(order);
  assert.deepEqual(receipt, { orderId: 'ord-1', totalCents: 2500, paymentId: 'pay-1', trackingId: 'trk-1' });
  assert.equal(inventory.available('A1'), 3);
  assert.deepEqual(payment.lookup('pay-1'), { customerId: 'c1', amountCents: 2500, refunded: false });
  assert.equal(shipping.shipments.length, 1);
});

test('out of stock fails before charging', () => {
  const { facade, payment } = setup({ stock: { A1: 1 } });
  assert.throws(() => facade.placeOrder(order), (err) => err instanceof OrderFailedError && err.cause instanceof OutOfStockError);
  assert.equal(payment.lookup('pay-1'), undefined);
});

test('declined payment releases the reserved stock', () => {
  const { facade, inventory } = setup({ declined: ['c1'] });
  assert.throws(() => facade.placeOrder(order), (err) => err instanceof OrderFailedError && err.cause instanceof PaymentDeclinedError);
  assert.equal(inventory.available('A1'), 5);
});

test('shipping failure refunds and releases', () => {
  const { facade, inventory, payment } = setup();
  assert.throws(() => facade.placeOrder({ ...order, address: '' }), OrderFailedError);
  assert.equal(inventory.available('A1'), 5);
  assert.equal(payment.lookup('pay-1').refunded, true);
});

test('subsystems validate their own input', () => {
  const inventory = new Inventory({ A1: 1 });
  assert.throws(() => inventory.reserve('A1', 0), RangeError);
  assert.throws(() => inventory.reserve('B2', 1), OutOfStockError);
  assert.throws(() => new PaymentService().charge('c', -1), RangeError);
  assert.throws(() => new PaymentService().refund('pay-9'), RangeError);
});

test('a failing refund does not keep the stock reserved, and both errors are reported', () => {
  class RefundsDown extends PaymentService {
    refund(paymentId) {
      throw new Error(`cannot refund ${paymentId}`);
    }
  }
  const inventory = new Inventory({ A1: 5 });
  const facade = new OrderFacade(inventory, new RefundsDown(), new ShippingService());
  assert.throws(() => facade.placeOrder({ ...order, address: '' }), (err) => {
    assert.ok(err instanceof OrderFailedError);
    assert.deepEqual(err.cause.errors.map((e) => e.message), ['shipping address is required', 'cannot refund pay-1']);
    return true;
  });
  assert.equal(inventory.available('A1'), 5);
});

test('a total above 2^53 is refused, because a number cannot hold every cent of it', () => {
  const { facade, inventory } = setup();
  assert.throws(() => facade.placeOrder({ ...order, quantity: 3, unitPriceCents: Number.MAX_SAFE_INTEGER }), OrderFailedError);
  assert.equal(inventory.available('A1'), 5);
});
