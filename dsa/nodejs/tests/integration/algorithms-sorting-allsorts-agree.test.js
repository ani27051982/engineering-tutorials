// Integration: all 11 sorting lessons agree with each other on seeded random inputs,
// the stable ones agree on records too, and every output feeds binarySearch/lowerBound.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import * as sorting from '../../algorithms/sorting/index.js';
import { binarySearch, lowerBound } from '../../algorithms/searching/binarysearch/binary-search.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

const SORT_NAMES = [
  'bubbleSort', 'selectionSort', 'insertionSort', 'mergeSort', 'quickSort', 'heapSort',
  'countingSort', 'radixSort', 'bucketSort', 'shellSort', 'timSort',
];
/** Comparator-based stable sorts and key-based stable sorts. */
const STABLE_BY_COMPARATOR = ['bubbleSort', 'insertionSort', 'mergeSort', 'timSort'];
const STABLE_BY_KEY = ['countingSort', 'radixSort', 'bucketSort'];

/** @param {string} name @returns {Function} */
const sortNamed = (name) => /** @type {Record<string, Function>} */ (/** @type {unknown} */ (sorting))[name];

/** @param {[number, string]} a @param {[number, string]} b */
const byKey = (a, b) => a[0] - b[0];

describe('all 11 sorts agree', () => {
  const random = mulberry32(11);
  const inputs = [
    [], [0], [3, 3, 3],
    ...Array.from({ length: 40 }, () => randomInts(random, randomInt(random, 0, 120), -300, 300)),
  ];

  it('every sort is exported by the sorting barrel', () => {
    for (const name of SORT_NAMES) assert.equal(typeof sortNamed(name), 'function', name);
  });

  it('every sort gives the same output as merge sort, without mutating the input', () => {
    for (const input of inputs) {
      const frozen = Object.freeze([...input]);
      const expected = sorting.mergeSort(frozen);
      for (const name of SORT_NAMES) assert.deepEqual(sortNamed(name)(frozen), expected, name);
    }
  });

  it('stable sorts agree on records with many equal keys', () => {
    for (let round = 0; round < 15; round += 1) {
      const records = randomInts(random, randomInt(random, 0, 90), -5, 5).map((k, i) => [k, `t${i}`]);
      const expected = sorting.mergeSort(records, byKey);
      for (const name of STABLE_BY_COMPARATOR) assert.deepEqual(sortNamed(name)(records, byKey), expected, name);
      for (const name of STABLE_BY_KEY) {
        assert.deepEqual(sortNamed(name)(records, (/** @type {[number, string]} */ r) => r[0]), expected, name);
      }
    }
  });

  it('every sorted output works with binarySearch and lowerBound', () => {
    for (const name of SORT_NAMES) {
      for (const input of inputs.slice(0, 15)) {
        const sorted = sortNamed(name)(input);
        for (const value of input) {
          const index = binarySearch(sorted, value);
          assert.equal(sorted[index], value);
          assert.equal(lowerBound(sorted, value), index);
        }
      }
    }
  });
});
