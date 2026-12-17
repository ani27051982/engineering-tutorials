// Unit tests: microservices/backendforfrontend
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CatalogService,
  MobileBff,
  WebBff,
  InvalidPageError,
  UnknownProductError,
  thumbnailUrl,
} from '../../microservices/backendforfrontend/backend-for-frontend.js';

const product = (id, category = 'shoes', stock = 1) => ({
  id, name: `Name ${id}`, description: `About ${id}`, priceCents: 1000, imageUrl: `https://img/${id}.jpg`, category, stock, weightGrams: 500,
});
const catalog = new CatalogService([product('p1'), product('p2', 'shoes', 0), product('p3', 'hats'), product('p4'), product('p5'), product('p6')]);

test('mobile cards have four fields and a thumbnail', () => {
  const page = new MobileBff(catalog).productList(1);
  assert.deepEqual(page.items.map((c) => c.id), ['p1', 'p2']);
  assert.equal(page.nextPage, 2);
  assert.deepEqual(Object.keys(page.items[0]), ['id', 'name', 'priceCents', 'thumbnailUrl']);
  assert.equal(page.items[0].thumbnailUrl, 'https://img/p1.jpg?w=200');
});

test('the mobile last page has no next page; past the end is empty', () => {
  const bff = new MobileBff(catalog);
  assert.equal(bff.productList(3).nextPage, null);
  assert.deepEqual(bff.productList(9).items, []);
});

test('mobile detail hides the stock count', () => {
  const detail = new MobileBff(catalog).productDetail('p2');
  assert.equal(detail.inStock, false);
  assert.equal('stock' in detail, false);
});

test('web page has page numbers and full views', () => {
  const page = new WebBff(catalog).productList(2);
  assert.deepEqual(page.items.map((v) => v.id), ['p5', 'p6']);
  assert.deepEqual([page.page, page.pageSize, page.totalItems, page.totalPages], [2, 4, 6, 2]);
  assert.equal(page.items[0].description, 'About p5');
});

test('web detail includes related items of the same category', () => {
  assert.deepEqual(new WebBff(catalog, { relatedLimit: 2 }).productDetail('p4').related.map((r) => r.id), ['p1', 'p2']);
  assert.deepEqual(new WebBff(catalog).productDetail('p3').related, []);
});

test('page sizes are per client and validated', () => {
  assert.equal(new MobileBff(catalog, { pageSize: 5 }).productList(1).items.length, 5);
  assert.equal(new WebBff(catalog, { pageSize: 6 }).productList(1).totalPages, 1);
  assert.throws(() => new MobileBff(catalog, { pageSize: 0 }), RangeError);
  assert.throws(() => new WebBff(catalog, { pageSize: 0 }), RangeError);
});

test('a page below 1 is an error', () => {
  assert.throws(() => new MobileBff(catalog).productList(0), InvalidPageError);
  assert.throws(() => new WebBff(catalog).productList(-1), InvalidPageError);
});

test('an unknown product is an error', () => {
  assert.throws(() => new MobileBff(catalog).productDetail('nope'), UnknownProductError);
  assert.throws(() => new WebBff(catalog).productDetail('nope'), UnknownProductError);
});

test('one general API fits neither client', () => {
  // Mobile through the general API would download every Product field it never shows.
  assert.ok(Object.keys(new MobileBff(catalog).productList(1).items[0]).length < Object.keys(product('x')).length);
  // Web through the general API: one list call plus one related call per product shown.
  assert.equal(1 + catalog.listProducts(0, 4).length, 5);
  assert.equal(thumbnailUrl('x.jpg'), 'x.jpg?w=200');
});
