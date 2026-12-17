// Regression: fixtures/regression/decorator.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { makeBeverage, BASE_PRICES, ADDON_PRICES, DISPLAY_NAMES } from '../../structural/decorator/coffee.js';

const fixture = loadFixture('decorator');

test('menu constants match the shared fixture menu', () => {
  assert.deepEqual({ ...BASE_PRICES }, fixture.menu.bases);
  assert.deepEqual({ ...ADDON_PRICES }, fixture.menu.addons);
  assert.deepEqual({ ...DISPLAY_NAMES }, fixture.menu.names);
});

for (const c of fixture.cases) {
  test(`decorator: ${c.base} + [${c.addons.join(', ')}]`, () => {
    const drink = makeBeverage(c.base, c.addons);
    assert.equal(drink.cost(), c.expected_cost);
    assert.equal(drink.description(), c.expected_description);
  });
}
