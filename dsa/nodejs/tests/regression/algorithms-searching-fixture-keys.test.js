// Regression: fixtures/regression/algorithms/searching.json, every key except the
// binarySearch/lowerBound/linearSearch replay of `cases`, which stays in algorithms-searching.test.js.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreCamelName, coreOutcome } from '../helpers/core-outcome.js';
import * as searching from '../../algorithms/searching/index.js';

const fixture = loadFixture('algorithms/searching.json');

/**
 * @param {string} snake e.g. `jump_search`
 * @returns {(sorted: readonly number[], target: number) => number}
 */
function searchNamed(snake) {
  const search = /** @type {Record<string, unknown>} */ (searching)[coreCamelName(snake)];
  assert.equal(typeof search, 'function', `searching barrel exports ${coreCamelName(snake)}`);
  return /** @type {(sorted: readonly number[], target: number) => number} */ (search);
}

describe('fixture algorithms/searching.json cases (all sorted searches)', () => {
  for (const c of fixture.cases) {
    it(c.name, () => {
      for (const algorithm of fixture.sorted_search_algorithms) {
        assert.equal(searchNamed(algorithm)(c.array, c.target), c.binary_search, algorithm);
      }
    });
  }
});

describe('fixture algorithms/searching.json sorted_search', () => {
  it('lists the four sorted searches', () => assert.equal(fixture.sorted_search_algorithms.length, 4));
  for (const c of fixture.sorted_search) {
    it(c.name, () => {
      for (const algorithm of fixture.sorted_search_algorithms) {
        assert.equal(searchNamed(algorithm)(c.array, c.target), c.expected, algorithm);
      }
      assert.equal(searching.lowerBound(c.array, c.target), c.lower_bound);
    });
  }
});

describe('fixture algorithms/searching.json linear_search', () => {
  for (const c of fixture.linear_search) {
    it(c.name, () => assert.equal(searching.linearSearch(c.array, c.target), c.expected));
  }
});

describe('fixture algorithms/searching.json search_rotated', () => {
  for (const c of fixture.search_rotated) {
    it(c.name, () => assert.equal(searching.searchRotated(c.array, c.target), c.expected));
  }
});

describe('fixture algorithms/searching.json ternary_search', () => {
  for (const c of fixture.ternary_search) {
    it(c.name, () => assert.equal(coreOutcome(() => searching.ternarySearch(c.array)), c.expected));
  }
});

describe('fixture algorithms/searching.json integer_sqrt', () => {
  for (const c of fixture.integer_sqrt) {
    it(`n = ${c.n}`, () => assert.equal(coreOutcome(() => searching.integerSqrt(c.n)), c.expected));
  }
});

describe('fixture algorithms/searching.json ship_within_days', () => {
  for (const c of fixture.ship_within_days) {
    it(c.name, () => assert.equal(coreOutcome(() => searching.shipWithinDays(c.weights, c.days)), c.expected));
  }
});

describe('fixture algorithms/searching.json min_eating_speed', () => {
  for (const c of fixture.min_eating_speed) {
    it(c.name, () => assert.equal(coreOutcome(() => searching.minEatingSpeed(c.piles, c.h)), c.expected));
  }
});
