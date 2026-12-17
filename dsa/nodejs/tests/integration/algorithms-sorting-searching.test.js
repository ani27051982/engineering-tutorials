// Integration 1: every existing sorting algorithm's output works with binarySearch and lowerBound.
// A new sort adds its own integration file (or reuses this pattern); keep this one to the existing sorts.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { insertionSort } from '../../algorithms/sorting/insertionsort/insertion-sort.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { quickSort } from '../../algorithms/sorting/quicksort/quick-sort.js';
import { heapSort } from '../../algorithms/sorting/heapsort/heap-sort.js';
import { countingSort } from '../../algorithms/sorting/countingsort/counting-sort.js';
import { binarySearch, lowerBound } from '../../algorithms/searching/binarysearch/binary-search.js';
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
