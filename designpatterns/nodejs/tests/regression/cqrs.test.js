// Regression: fixtures/regression/cqrs.json (operation scripts).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { CatalogProjector, CatalogWriteModel, ProductListView } from '../../microservices/cqrs/cqrs.js';

function run(ops) {
  const writeModel = new CatalogWriteModel();
  const view = new ProductListView();
  const projector = new CatalogProjector(writeModel, view);
  const table = {
    create_product: (sku, name, category, price) => { writeModel.createProduct(sku, name, category, price); return null; },
    change_price: (sku, price) => { writeModel.changePrice(sku, price); return null; },
    adjust_stock: (sku, delta) => { writeModel.adjustStock(sku, delta); return null; },
    project: () => projector.project(),
    lag: () => projector.lag(),
    list_category: (category) => view.listCategory(category)
      .map((r) => ({ sku: r.sku, name: r.name, price_cents: r.priceCents, in_stock: r.inStock })),
    categories: () => view.categories(),
  };
  return ops.map(([op, ...args]) => {
    try {
      return table[op](...args);
    } catch {
      return ERROR;
    }
  });
}

for (const c of loadFixture('cqrs').cases) {
  test(`cqrs: ${c.name}`, () => {
    assert.deepEqual(run(c.ops), c.expected);
  });
}
