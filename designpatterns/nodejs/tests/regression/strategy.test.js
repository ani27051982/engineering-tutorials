// Regression: fixtures/regression/strategy.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { createPricingStrategy } from '../../behavioral/strategy/pricing-strategy.js';

for (const [i, c] of loadFixture('strategy').cases.entries()) {
  test(`strategy #${i}: ${c.strategy} ${JSON.stringify(c.params)} ${c.unit_price_cents}x${c.quantity}`, () => {
    assert.equal(createPricingStrategy(c.strategy, c.params).price(c.unit_price_cents, c.quantity), c.expected_cents);
  });
}
