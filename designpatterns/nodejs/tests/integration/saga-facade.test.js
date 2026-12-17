// Integration 2: an orchestrated saga whose steps call the facade's subsystems.
// A failing payment compensates the stock reservation.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Saga, SagaStatus } from '../../microservices/saga/saga.js';
import { Inventory, PaymentService, ShippingService } from '../../structural/facade/order-facade.js';

function orderSaga({ inventory, payment, shipping }) {
  return new Saga([
    {
      name: 'reserve_stock',
      action: (ctx) => inventory.reserve(ctx.sku, ctx.quantity),
      compensate: (ctx) => inventory.release(ctx.sku, ctx.quantity),
    },
    {
      name: 'charge_card',
      action: (ctx) => {
        ctx.paymentId = payment.charge(ctx.customerId, ctx.unitPriceCents * ctx.quantity);
      },
      compensate: (ctx) => payment.refund(ctx.paymentId),
    },
    {
      name: 'ship',
      action: (ctx) => {
        ctx.trackingId = shipping.ship(ctx.address, ctx.sku, ctx.quantity);
      },
      compensate: () => {
        // Shipping is the last step: if it succeeded, nothing after it can fail.
      },
    },
  ]);
}

const request = () => ({ customerId: 'c1', sku: 'A1', quantity: 3, unitPriceCents: 500, address: '1 Main St' });

test('successful saga reserves, charges and ships', async () => {
  const systems = { inventory: new Inventory({ A1: 10 }), payment: new PaymentService(), shipping: new ShippingService() };
  const ctx = request();
  const result = await orderSaga(systems).run(ctx);
  assert.equal(result.status, SagaStatus.COMPLETED);
  assert.deepEqual(result.log, ['do:reserve_stock', 'do:charge_card', 'do:ship']);
  assert.equal(systems.inventory.available('A1'), 7);
  assert.equal(systems.payment.lookup(ctx.paymentId).amountCents, 1500);
  assert.equal(ctx.trackingId, 'trk-1');
});

test('declined payment compensates and restores stock', async () => {
  const systems = { inventory: new Inventory({ A1: 10 }), payment: new PaymentService({ declinedCustomers: ['c1'] }), shipping: new ShippingService() };
  const result = await orderSaga(systems).run(request());
  assert.equal(result.status, SagaStatus.COMPENSATED);
  assert.deepEqual(result.log, ['do:reserve_stock', 'fail:charge_card', 'undo:reserve_stock']);
  assert.equal(systems.inventory.available('A1'), 10);
  assert.equal(systems.shipping.shipments.length, 0);
});

test('shipping failure refunds the payment and restores stock', async () => {
  const systems = { inventory: new Inventory({ A1: 10 }), payment: new PaymentService(), shipping: new ShippingService() };
  const ctx = { ...request(), address: '' };
  const result = await orderSaga(systems).run(ctx);
  assert.equal(result.status, SagaStatus.COMPENSATED);
  assert.deepEqual(result.log, ['do:reserve_stock', 'do:charge_card', 'fail:ship', 'undo:charge_card', 'undo:reserve_stock']);
  assert.equal(systems.payment.lookup(ctx.paymentId).refunded, true);
  assert.equal(systems.inventory.available('A1'), 10);
});
