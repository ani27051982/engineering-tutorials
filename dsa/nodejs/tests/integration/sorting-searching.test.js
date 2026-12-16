// Integration 1: every sorting algorithm's output works with binarySearch and lowerBound.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  insertionSort, mergeSort, quickSort, heapSort, countingSort,
} from '../../algorithms/sorting/sorting.js';
import { binarySearch, lowerBound } from '../../algorithms/searching/searching.js';
import { mulberry32, randomInts } from '../helpers/random.js';

const sorts = { insertionSort, mergeSort, quickSort, heapSort, countingSort };

describe('sorting feeds searching', () => {
  const random = mulberry32(42);
  const inputs = [[], [1], [5, 5, 5], ...Array.from({ length: 20 }, () => randomInts(random, 40, -20, 20))];

  for (const [name, sort] of Object.entries(sorts)) {
    it(`${name}: every element is found at its leftmost position`, () => {
      for (const input of inputs) {
        const sorted = sort(input);
        for (const value of input) {
          const index = binarySearch(sorted, value);
          assert.equal(sorted[index], value);
          assert.ok(index === 0 || sorted[index - 1] < value, 'binarySearch must be leftmost');
          assert.equal(lowerBound(sorted, value), index);
        }
        // A value that is not present: lowerBound is the insertion point, binarySearch is -1.
        assert.equal(binarySearch(sorted, 1000), -1);
        assert.equal(lowerBound(sorted, 1000), sorted.length);
      }
    });
  }
});
