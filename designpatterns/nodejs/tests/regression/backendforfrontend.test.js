// Regression: fixtures/regression/backendforfrontend.json
// The BFFs return camelCase objects (JavaScript style); the fixture uses the
// contract's snake_case names, so results are converted before comparing.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { CatalogService, MobileBff, WebBff } from '../../microservices/backendforfrontend/backend-for-frontend.js';

const fixture = loadFixture('backendforfrontend');
const camel = (s) => s.replace(/_([a-z])/g, (_, ch) => ch.toUpperCase());
const snake = (s) => s.replace(/[A-Z]/g, (ch) => `_${ch.toLowerCase()}`);

/** @param {any} value @returns {any} */
function toSnake(value) {
  if (Array.isArray(value)) return value.map(toSnake);
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [snake(k), toSnake(v)]));
  }
  return value;
}

const catalog = new CatalogService(fixture.products.map((p) => Object.fromEntries(Object.entries(p).map(([k, v]) => [camel(k), v]))));
const bffs = {
  mobile: new MobileBff(catalog, { pageSize: fixture.mobile_page_size }),
  web: new WebBff(catalog, { pageSize: fixture.web_page_size, relatedLimit: fixture.related_limit }),
};

for (const c of fixture.cases) {
  test(`backend for frontend: ${c.name}`, () => {
    for (const r of c.requests) {
      let actual;
      try {
        actual = toSnake(bffs[r.client][camel(r.op)](r.arg));
      } catch {
        actual = ERROR;
      }
      assert.deepEqual(actual, r.expected, `${r.client} ${r.op} ${r.arg}`);
    }
  });
}
