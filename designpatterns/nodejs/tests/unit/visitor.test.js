// Unit tests: behavioral/visitor
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  Book,
  Electronics,
  Food,
  CartVisitor,
  ShoppingCart,
  TaxVisitor,
  ShippingVisitor,
  WeightVisitor,
  InvalidItemError,
  createItem,
} from '../../behavioral/visitor/shopping-cart.js';

/** Records which visit method ran, to prove the double dispatch. */
class RecordingVisitor extends CartVisitor {
  calls = [];

  visitBook(book) {
    this.calls.push(`book:${book.name}`);
  }

  visitElectronics(item) {
    this.calls.push(`electronics:${item.name}`);
  }

  visitFood(item) {
    this.calls.push(`food:${item.name}`);
  }
}

const sampleCart = () =>
  new ShoppingCart().add(new Book('Dune', 1999, 400)).add(new Electronics('Headphones', 4999, 250)).add(new Food('Coffee', 1250, 1000));

const shippingOf = (item) => {
  const shipping = new ShippingVisitor();
  item.accept(shipping);
  return shipping.perItemCents()[0];
};

test('accept calls the method for the item\'s own kind, in cart order', () => {
  const visitor = new RecordingVisitor();
  sampleCart().accept(visitor);
  assert.deepEqual(visitor.calls, ['book:Dune', 'electronics:Headphones', 'food:Coffee']);
});

test('tax rates per kind and total', () => {
  const tax = new TaxVisitor();
  sampleCart().accept(tax);
  assert.deepEqual(tax.perItemCents(), [0, 900, 63]); // 899.82 -> 900, 62.5 -> 63
  assert.equal(tax.totalCents(), 963);
});

test('tax rounds half up', () => {
  const tax = new TaxVisitor();
  new ShoppingCart().add(new Electronics('Cable', 250, 1)).add(new Food('Gum', 10, 1)).add(new Food('Bit', 9, 1)).accept(tax);
  assert.deepEqual(tax.perItemCents(), [45, 1, 0]);
});

test('shipping boundaries', () => {
  assert.equal(shippingOf(new Book('b', 1, 500)), 199);
  assert.equal(shippingOf(new Book('b', 1, 501)), 399);
  assert.equal(shippingOf(new Electronics('e', 1, 0)), 499);
  assert.equal(shippingOf(new Electronics('e', 1, 1)), 599);
  assert.equal(shippingOf(new Electronics('e', 1, 1000)), 599);
  assert.equal(shippingOf(new Electronics('e', 1, 1001)), 699);
  assert.equal(shippingOf(new Food('f', 1, 0)), 150);
  assert.equal(shippingOf(new Food('f', 1, 600)), 150);
  assert.equal(shippingOf(new Food('f', 1, 601)), 175);
});

test('WeightVisitor is a new operation that needed no item change', () => {
  const weight = new WeightVisitor();
  sampleCart().accept(weight);
  assert.equal(weight.totalGrams(), 1650);
});

test('empty cart gives zero totals', () => {
  const tax = new TaxVisitor();
  const shipping = new ShippingVisitor();
  const cart = new ShoppingCart();
  cart.accept(tax);
  cart.accept(shipping);
  assert.deepEqual([tax.perItemCents(), tax.totalCents(), shipping.totalCents()], [[], 0, 0]);
});

test('items() returns a copy in insertion order', () => {
  const cart = sampleCart();
  cart.items().length = 0;
  assert.deepEqual(cart.items().map((i) => i.name), ['Dune', 'Headphones', 'Coffee']);
});

test('invalid items are rejected', () => {
  assert.throws(() => new Book('', 1, 1), InvalidItemError);
  assert.throws(() => new Food('x', -1, 1), InvalidItemError);
  assert.throws(() => new Electronics('x', 1, -1), InvalidItemError);
  assert.throws(() => new Food('x', 1.5, 1), InvalidItemError);
  assert.throws(() => createItem('toy', 'Ball', 1, 1), InvalidItemError);
  assert.throws(() => createItem('constructor', 'x', 1, 1), InvalidItemError);
  assert.throws(() => new ShoppingCart().add({ name: 'fake' }), TypeError);
});

test('items are immutable and the factory builds the right class', () => {
  const tea = createItem('food', 'Tea', 300, 100);
  assert.ok(tea instanceof Food);
  assert.ok(Object.isFrozen(tea));
});

test('a visitor missing a method fails loudly instead of skipping the item', () => {
  class BooksOnly extends CartVisitor {
    visitBook() {}
  }
  assert.throws(() => sampleCart().accept(new BooksOnly()), /does not handle electronics/);
});
