// Integration: Interpreter expressions as Strategy pricing rules and inside a
// new Visitor.
//
// 1. ExpressionPricing adapts a parsed rule over `unit` and `qty` to the
//    strategy lesson's PricingStrategy, so a rule written as text drops into
//    the existing PriceCalculator.
// 2. ExpressionShippingVisitor is a new cart operation (no item class
//    changes) whose per-kind rules are expressions over `price` and `weight`.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parse, ExpressionSyntaxError } from '../../behavioral/interpreter/expression.js';
import { PricingStrategy, PriceCalculator, PercentagePricing, BulkPricing } from '../../behavioral/strategy/pricing-strategy.js';
import { Book, Electronics, Food, CartVisitor, ShoppingCart, ShippingVisitor } from '../../behavioral/visitor/shopping-cart.js';

/** A pricing strategy whose formula is text, parsed once and evaluated per line. */
class ExpressionPricing extends PricingStrategy {
  #rule;

  constructor(rule) {
    super();
    this.#rule = parse(rule);
  }

  compute(unitPriceCents, quantity) {
    return this.#rule.evaluate({ unit: unitPriceCents, qty: quantity });
  }
}

/** Shipping from per-kind expression rules; no item class changes. */
class ExpressionShippingVisitor extends CartVisitor {
  #rules;
  perItem = [];

  constructor(rules) {
    super();
    this.#rules = new Map(Object.entries(rules).map(([kind, rule]) => [kind, parse(rule)]));
  }

  #charge(kind, item) {
    this.perItem.push(this.#rules.get(kind).evaluate({ price: item.priceCents, weight: item.weightGrams }));
  }

  visitBook(book) {
    this.#charge('book', book);
  }

  visitElectronics(item) {
    this.#charge('electronics', item);
  }

  visitFood(item) {
    this.#charge('food', item);
  }
}

test('an expression rule is a drop-in pricing strategy', () => {
  const calc = new PriceCalculator(new ExpressionPricing('unit * qty - qty / 10 * unit'));
  assert.equal(calc.total([{ unitPriceCents: 1000, quantity: 25 }]), 23000); // every tenth free
  assert.equal(calc.total([{ unitPriceCents: 1000, quantity: 9 }]), 9000);
  calc.setStrategy(new PercentagePricing(10));
  assert.equal(calc.total([{ unitPriceCents: 1000, quantity: 25 }]), 22500);
});

test('an expression matches the built-in bulk strategy above the threshold', () => {
  const asText = new ExpressionPricing('(unit - 100) * qty');
  for (const qty of [10, 11, 50]) {
    assert.equal(asText.price(1000, qty), new BulkPricing(10, 100).price(1000, qty));
  }
});

test('a bad rule is rejected when it is loaded, not at checkout', () => {
  assert.throws(() => new ExpressionPricing('unit * * qty'), ExpressionSyntaxError);
});

test('shipping rules as expressions in a new visitor', () => {
  const cart = new ShoppingCart()
    .add(new Book('Dune', 1999, 400))
    .add(new Electronics('Headphones', 4999, 250))
    .add(new Food('Coffee beans', 1250, 1000));
  const promo = new ExpressionShippingVisitor({
    book: '199 + weight / 1000 * 100',
    electronics: 'price / 100 + 300',
    food: 'weight / 100 * 30',
  });
  const standard = new ShippingVisitor();
  cart.accept(promo);
  cart.accept(standard);
  assert.deepEqual(promo.perItem, [199, 349, 300]);
  assert.deepEqual(standard.perItemCents(), [199, 599, 250]);
  assert.equal(promo.perItem.reduce((a, b) => a + b, 0) - standard.totalCents(), -200);
});
