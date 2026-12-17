// Regression: fixtures/regression/visitor.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import {
  TAX_PERCENT,
  InvalidItemError,
  ShoppingCart,
  TaxVisitor,
  ShippingVisitor,
  WeightVisitor,
  createItem,
} from '../../behavioral/visitor/shopping-cart.js';

const fixture = loadFixture('visitor');

test('visitor: tax rates match the fixture', () => {
  assert.deepEqual({ ...TAX_PERCENT }, fixture.tax_percent);
});

for (const c of fixture.cases) {
  test(`visitor: ${c.name}`, () => {
    let actual;
    try {
      const cart = new ShoppingCart();
      for (const item of c.items) cart.add(createItem(item.kind, item.name, item.price_cents, item.weight_grams));
      const tax = new TaxVisitor();
      const shipping = new ShippingVisitor();
      const weight = new WeightVisitor();
      for (const visitor of [tax, shipping, weight]) cart.accept(visitor);
      actual = {
        tax_cents: tax.perItemCents(),
        tax_total_cents: tax.totalCents(),
        shipping_cents: shipping.perItemCents(),
        shipping_total_cents: shipping.totalCents(),
        weight_total_grams: weight.totalGrams(),
      };
    } catch (err) {
      assert.ok(err instanceof InvalidItemError, String(err));
      actual = ERROR;
    }
    assert.deepEqual(actual, c.expected);
  });
}
