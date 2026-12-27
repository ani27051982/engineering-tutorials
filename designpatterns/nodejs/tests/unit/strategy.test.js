// Unit tests: behavioral/strategy
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  RegularPricing,
  PercentagePricing,
  BulkPricing,
  PriceCalculator,
  createPricingStrategy,
  UnknownStrategyError,
} from '../../behavioral/strategy/pricing-strategy.js';

test('regular is unit price times quantity', () => {
  assert.equal(new RegularPricing().price(1999, 3), 5997);
  assert.equal(new RegularPricing().price(1999, 0), 0);
});

test('percentage rounds half up to the cent', () => {
  assert.equal(new PercentagePricing(10).price(1999, 3), 5397); // 5397.3 -> 5397
  assert.equal(new PercentagePricing(50).price(1, 1), 1); // 0.5 -> 1 (half up)
  assert.equal(new PercentagePricing(100).price(999, 2), 0);
});

test('bulk discount applies at the threshold, inclusive', () => {
  const bulk = new BulkPricing(10, 100);
  assert.equal(bulk.price(1000, 9), 9000);
  assert.equal(bulk.price(1000, 10), 9000);
  assert.equal(bulk.price(1000, 11), 9900);
});

test('bulk discount never makes the price negative', () => {
  assert.equal(new BulkPricing(1, 500).price(300, 2), 0);
});

test('invalid parameters are rejected', () => {
  assert.throws(() => new PercentagePricing(101), RangeError);
  assert.throws(() => new PercentagePricing(2.5), RangeError);
  assert.throws(() => new BulkPricing(0, 1), RangeError);
  assert.throws(() => new BulkPricing(1, -1), RangeError);
  assert.throws(() => new RegularPricing().price(-1, 1), RangeError);
  assert.throws(() => new RegularPricing().price(1, 1.5), RangeError);
});

test('factory builds strategies from fixture-style names', () => {
  assert.ok(createPricingStrategy('regular') instanceof RegularPricing);
  assert.equal(createPricingStrategy('percentage', { percent: 15 }).price(333, 1), 283);
  assert.equal(createPricingStrategy('bulk', { threshold: 2, discount_cents: 10 }).price(100, 2), 180);
  assert.throws(() => createPricingStrategy('free'), UnknownStrategyError);
});

test('calculator swaps strategies at run time', () => {
  const calc = new PriceCalculator();
  const lines = [{ unitPriceCents: 1000, quantity: 2 }, { unitPriceCents: 500, quantity: 1 }];
  assert.equal(calc.total(lines), 2500);
  calc.setStrategy(new PercentagePricing(20));
  assert.equal(calc.total(lines), 2000);
});

test('a total too large to be exact is an error, not a price that is a cent off', () => {
  for (const strategy of [new RegularPricing(), new PercentagePricing(10), new BulkPricing(1, 1)]) {
    assert.throws(() => strategy.price(Number.MAX_SAFE_INTEGER, 3), RangeError);
    assert.throws(() => strategy.price(2 ** 60, 1), RangeError);
  }
  assert.equal(new RegularPricing().price(90_000_000_000_000, 1), 90_000_000_000_000);
});
