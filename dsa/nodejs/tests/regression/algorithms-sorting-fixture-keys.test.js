// Regression: the extended keys of fixtures/regression/algorithms/sorting.json
// (extra_cases, wide_range_cases, stability_cases) against EVERY sort the fixture lists.
// The fixture's own lists (algorithms, wide_range_algorithms, stable_algorithms) decide
// which sort runs which key, so a new name in the fixture fails here until it is wired.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreCamelName } from '../helpers/core-outcome.js';
import * as sorting from '../../algorithms/sorting/index.js';

const fixture = loadFixture('algorithms/sorting.json');

/** Comparison sorts take a comparator; counting/radix/bucket take an integer key extractor. */
const KEY_SORTS = new Set(['countingSort', 'radixSort', 'bucketSort']);

/**
 * @param {string} snake fixture name, e.g. `tim_sort`
 * @returns {Function}
 */
function sortNamed(snake) {
  const sort = /** @type {Record<string, unknown>} */ (sorting)[coreCamelName(snake)];
  assert.equal(typeof sort, 'function', `sorting barrel exports ${coreCamelName(snake)}`);
  return /** @type {Function} */ (sort);
}

/**
 * Sorts `[key, tag]` records by key only, through the API this sort offers.
 * @param {string} snake
 * @param {ReadonlyArray<[number, string]>} records
 * @returns {Array<[number, string]>}
 */
function sortRecords(snake, records) {
  const name = coreCamelName(snake);
  const sort = sortNamed(snake);
  return KEY_SORTS.has(name) ? sort(records, (/** @type {[number, string]} */ r) => r[0])
    : sort(records, (/** @type {[number, string]} */ a, /** @type {[number, string]} */ b) => a[0] - b[0]);
}

describe('fixture algorithms/sorting.json algorithm lists', () => {
  it('lists the 11 sorts, all exported', () => {
    assert.equal(fixture.algorithms.length, 11);
    for (const name of fixture.algorithms) sortNamed(name);
  });
  it('wide_range and stable lists are subsets of the algorithms', () => {
    for (const name of [...fixture.wide_range_algorithms, ...fixture.stable_algorithms]) {
      assert.ok(fixture.algorithms.includes(name), name);
    }
  });
});

/**
 * @param {string} key fixture key with `{ name, input, expected }` cases
 * @param {readonly string[]} algorithms
 */
function describeValueKey(key, algorithms) {
  for (const algorithm of algorithms) {
    describe(`fixture algorithms/sorting.json ${key} via ${coreCamelName(algorithm)}`, () => {
      it('has cases', () => assert.ok(fixture[key].length > 0));
      for (const { name, input, expected } of fixture[key]) {
        it(name, () => {
          const before = [...input];
          assert.deepEqual(sortNamed(algorithm)(input), expected);
          assert.deepEqual(input, before, 'input must not be mutated');
        });
      }
    });
  }
}

describeValueKey('extra_cases', fixture.algorithms);
describeValueKey('wide_range_cases', fixture.wide_range_algorithms);

for (const algorithm of fixture.stable_algorithms) {
  describe(`fixture algorithms/sorting.json stability_cases via ${coreCamelName(algorithm)}`, () => {
    it('has cases', () => assert.ok(fixture.stability_cases.length > 0));
    for (const { name, records, expected } of fixture.stability_cases) {
      it(name, () => {
        assert.deepEqual(sortRecords(algorithm, records), expected);
      });
    }
  });
}
