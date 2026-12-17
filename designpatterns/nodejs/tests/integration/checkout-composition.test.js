// Integration 5: factory + decorator + strategy + builder in one checkout flow.
//
// A café order is priced from decorated drinks, discounted by a strategy,
// sent to a payment API as a request built by the builder, and confirmed to
// the customer through a notifier from the factory.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { makeBeverage } from '../../structural/decorator/coffee.js';
import { createPricingStrategy } from '../../behavioral/strategy/pricing-strategy.js';
import { HttpRequestBuilder } from '../../creational/builder/http-request-builder.js';
import { NotificationFactory } from '../../creational/factorymethod/notification-factory.js';

/**
 * @param {{base: string, addons: string[], quantity: number, strategy: string, params?: object, channel: string, to: string}} order
 */
function checkout(order) {
  const drink = makeBeverage(order.base, order.addons);
  const total = createPricingStrategy(order.strategy, order.params).price(drink.cost(), order.quantity);
  const paymentRequest = new HttpRequestBuilder()
    .method('POST')
    .url('https://payments.example.com/charges')
    .header('Content-Type', 'application/json')
    .header('Idempotency-Key', `order-${order.to}`)
    .body(JSON.stringify({ amount_cents: total, description: drink.description() }))
    .timeout(2000)
    .build();
  const confirmation = new NotificationFactory()
    .create(order.channel)
    .send(order.to, `${order.quantity} x ${drink.description()} = ${total} cents`);
  return { total, paymentRequest, confirmation };
}

test('bulk discount on decorated drinks, confirmed by SMS', () => {
  const result = checkout({
    base: 'espresso',
    addons: ['milk', 'whip'],
    quantity: 10,
    strategy: 'bulk',
    params: { threshold: 10, discount_cents: 20 },
    channel: 'sms',
    to: '+15550100',
  });
  assert.equal(result.total, 3000); // (200 + 50 + 70 - 20) * 10
  assert.equal(result.paymentRequest.method, 'POST');
  assert.deepEqual(JSON.parse(result.paymentRequest.body), { amount_cents: 3000, description: 'Espresso, Milk, Whip' });
  assert.equal(result.confirmation, '[SMS] to=+15550100 body=10 x Espresso, Milk, Whip = 3000 cents');
});

test('percentage discount, confirmed by email', () => {
  const result = checkout({
    base: 'house_blend',
    addons: ['sugar'],
    quantity: 3,
    strategy: 'percentage',
    params: { percent: 15 },
    channel: 'email',
    to: 'kim@example.com',
  });
  assert.equal(result.total, 434); // 170 * 3 = 510 -> 433.5 -> 434
  assert.equal(result.paymentRequest.headers['idempotency-key'], 'order-kim@example.com');
  assert.match(result.confirmation, /^\[EMAIL\] to=kim@example.com body=3 x House Blend, Sugar = 434 cents$/);
});

test('an unknown channel aborts the flow', () => {
  assert.throws(() =>
    checkout({ base: 'espresso', addons: [], quantity: 1, strategy: 'regular', channel: 'pigeon', to: 'x' }),
  );
});
