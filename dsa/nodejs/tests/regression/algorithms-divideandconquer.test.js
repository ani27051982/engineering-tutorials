// Regression: fixtures/regression/algorithms/divideandconquer.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { mergeSortCountInversions } from '../../algorithms/divideandconquer/mergesort/merge-sort-inversions.js';
import { quickselect } from '../../algorithms/divideandconquer/quickselect/quickselect.js';
import { closestPair } from '../../algorithms/divideandconquer/closestpair/closest-pair.js';
import { strassen } from '../../algorithms/divideandconquer/strassen/strassen.js';

const fixture = loadFixture('algorithms/divideandconquer.json');

/**
 * Runs `fn`, turning the lesson's documented error (RangeError) into the fixture value "error".
 * @param {() => unknown} fn
 * @returns {unknown}
 */
function outcome(fn) {
  try {
    return fn();
  } catch (error) {
    if (error instanceof RangeError) return 'error';
    throw error;
  }
}

describe('fixture algorithms/divideandconquer.json', () => {
  it('has every key', () => {
    for (const key of ['inversions', 'quickselect', 'closest_pair', 'strassen']) assert.ok(fixture[key].length > 0, key);
  });
  for (const c of fixture.inversions) {
    it(`inversions: ${c.name}`, () => {
      const before = [...c.array];
      assert.deepEqual(mergeSortCountInversions(c.array), { sorted: c.sorted, inversions: c.inversions });
      assert.deepEqual(c.array, before, 'input must not be mutated');
    });
  }
  for (const c of fixture.quickselect) {
    it(`quickselect: ${c.name}`, () => {
      const before = [...c.array];
      assert.deepEqual(outcome(() => quickselect(c.array, c.k)), c.expected);
      assert.deepEqual(c.array, before, 'input must not be mutated');
    });
  }
  for (const c of fixture.closest_pair) {
    it(`closest_pair: ${c.name}`, () => assert.deepEqual(outcome(() => closestPair(c.points)), c.expected));
  }
  for (const c of fixture.strassen) {
    it(`strassen: ${c.name}`, () => assert.deepEqual(outcome(() => strassen(c.a, c.b)), c.expected));
  }
});
