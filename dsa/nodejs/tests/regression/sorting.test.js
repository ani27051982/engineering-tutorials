// Regression: fixtures/regression/sorting.json against every sort.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import {
  insertionSort, mergeSort, quickSort, heapSort, countingSort,
} from '../../algorithms/sorting/sorting.js';

const sorts = { insertionSort, mergeSort, quickSort, heapSort, countingSort };
const { cases } = loadFixture('sorting');

for (const [sortName, sort] of Object.entries(sorts)) {
  describe(`fixture sorting.json via ${sortName}`, () => {
    for (const { name, input, expected } of cases) {
      it(name, () => {
        const before = [...input];
        assert.deepEqual(sort(input), expected);
        assert.deepEqual(input, before, 'input must not be mutated');
      });
    }
  });
}
