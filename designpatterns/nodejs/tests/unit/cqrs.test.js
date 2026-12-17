// Unit tests: microservices/cqrs
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CatalogProjector, CatalogWriteModel, CommandRejectedError, PriceChanged, ProductCreated, ProductListView,
  StockAdjusted,
} from '../../microservices/cqrs/cqrs.js';

function setup() {
  const write = new CatalogWriteModel();
  const view = new ProductListView();
  return { write, view, projector: new CatalogProjector(write, view) };
}

test('commands record events with consecutive positions', () => {
  const { write } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 1200);
  write.changePrice('p1', 999);
  write.adjustStock('p1', 4);
  assert.deepEqual(write.eventsAfter(0), [
    new ProductCreated(1, 'p1', 'Mug', 'kitchen', 1200),
    new PriceChanged(2, 'p1', 999),
    new StockAdjusted(3, 'p1', 4, 4),
  ]);
  assert.equal(write.eventsAfter(2).length, 1);
  assert.equal(write.lastPosition(), 3);
});

test('the read side is stale until projected', () => {
  const { write, view, projector } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 1200);
  assert.deepEqual(view.listCategory('kitchen'), []);
  assert.equal(projector.lag(), 1);
  assert.equal(projector.project(), 1);
  assert.deepEqual(view.listCategory('kitchen'), [{ sku: 'p1', name: 'Mug', priceCents: 1200, inStock: false }]);
  write.adjustStock('p1', 2);
  assert.equal(view.listCategory('kitchen')[0].inStock, false);
  projector.project();
  assert.equal(view.listCategory('kitchen')[0].inStock, true);
  assert.equal(projector.lag(), 0);
});

test('rows are sorted by sku within a category and categories are sorted', () => {
  const { write, view, projector } = setup();
  write.createProduct('b2', 'Pan', 'kitchen', 2500);
  write.createProduct('a1', 'Lamp', 'living', 4000);
  write.createProduct('a3', 'Bowl', 'kitchen', 800);
  projector.project();
  assert.deepEqual(view.listCategory('kitchen').map((r) => r.sku), ['a3', 'b2']);
  assert.deepEqual(view.categories(), ['kitchen', 'living']);
  assert.deepEqual(view.listCategory('garden'), []);
});

test('create product validation', () => {
  const { write } = setup();
  for (const args of [['', 'Mug', 'kitchen', 100], ['p1', '', 'kitchen', 100], ['p1', 'Mug', '', 100],
    ['p1', 'Mug', 'kitchen', 0], ['p1', 'Mug', 'kitchen', -5]]) {
    assert.throws(() => write.createProduct(...args), CommandRejectedError);
  }
  assert.equal(write.lastPosition(), 0);
});

test('duplicate and unknown skus are rejected', () => {
  const { write } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 100);
  assert.throws(() => write.createProduct('p1', 'Cup', 'kitchen', 100), CommandRejectedError);
  assert.throws(() => write.changePrice('p9', 100), CommandRejectedError);
  assert.throws(() => write.adjustStock('p9', 1), CommandRejectedError);
  assert.throws(() => write.changePrice('p1', 0), CommandRejectedError);
  assert.equal(write.lastPosition(), 1);
});

test('stock cannot go below zero and a zero delta is rejected', () => {
  const { write } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 100);
  assert.throws(() => write.adjustStock('p1', -1), CommandRejectedError);
  assert.throws(() => write.adjustStock('p1', 0), CommandRejectedError);
  write.adjustStock('p1', 3);
  write.adjustStock('p1', -3); // down to exactly zero is fine
  assert.equal(write.eventsAfter(0).at(-1).quantity, 0);
});

test('setting the same price is accepted and recorded', () => {
  const { write } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 100);
  write.changePrice('p1', 100);
  assert.equal(write.lastPosition(), 2);
});

test('a new view can be rebuilt from scratch from the events', () => {
  const { write, projector, view } = setup();
  write.createProduct('p1', 'Mug', 'kitchen', 100);
  write.changePrice('p1', 150);
  projector.project();
  const fresh = new ProductListView();
  assert.equal(new CatalogProjector(write, fresh).project(), 2);
  assert.deepEqual(fresh.listCategory('kitchen'), view.listCategory('kitchen'));
});
