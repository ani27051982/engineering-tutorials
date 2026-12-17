/**
 * Unit-test contract shared by every sorting lesson: numeric order, no input
 * mutation, optional comparator support and optional stability.
 * Each sort's own unit test file calls {@link describeSortContract} and then
 * adds the tests specific to that algorithm.
 *
 * Later lessons READ this file; they should never need to edit it.
 *
 * @module tests/helpers/sorting-contract
 *
 * @author Animesh Kumar Dubey
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

/** Small inputs covering empty, single, sorted, reversed, duplicates and negatives. */
export const SORT_SAMPLES = Object.freeze([
  [],
  [7],
  [2, 1],
  [1, 2, 3, 4, 5],
  [5, 4, 3, 2, 1],
  [3, 1, 3, 2, 1, 3],
  [0, -5, 12, -1, 7, -5],
  [4, 4, 4, 4],
]);

/**
 * @typedef {object} SortContractOptions
 * @property {boolean} [comparator=false] the sort accepts a comparator as its 2nd argument
 * @property {boolean} [stable=false] the sort keeps equal keys in input order (needs comparator)
 */

/**
 * Declares the generic sorting tests for one sort.
 * @param {string} name e.g. `"mergeSort"`
 * @param {Function} sort `(input, compare?) => newSortedArray`
 * @param {SortContractOptions} [options]
 * @returns {void}
 */
export function describeSortContract(name, sort, { comparator = false, stable = false } = {}) {
  describe(`${name} (sorting contract)`, () => {
    it('sorts numbers ascending (numerically, not as strings)', () => {
      for (const input of SORT_SAMPLES) {
        assert.deepEqual(sort(input), [...input].sort((a, b) => a - b), `input ${JSON.stringify(input)}`);
      }
      assert.deepEqual(sort([10, 9, 100, 1]), [1, 9, 10, 100]);
    });

    it('never mutates its input and returns a new array', () => {
      const input = Object.freeze([3, 1, 2]);
      const out = sort(input);
      assert.deepEqual(input, [3, 1, 2]);
      assert.notEqual(out, input);
    });

    if (comparator) {
      it('accepts a custom comparator (descending strings)', () => {
        assert.deepEqual(sort(['b', 'c', 'a'], (x, y) => (x < y ? 1 : x > y ? -1 : 0)), ['c', 'b', 'a']);
      });
    }

    if (stable) {
      it('keeps equal keys in input order (stable)', () => {
        const people = [
          { name: 'Ann', age: 30 }, { name: 'Bob', age: 25 }, { name: 'Cid', age: 30 }, { name: 'Dee', age: 25 },
        ];
        assert.deepEqual(sort(people, (a, b) => a.age - b.age).map((p) => p.name), ['Bob', 'Dee', 'Ann', 'Cid']);
      });
    }
  });
}
