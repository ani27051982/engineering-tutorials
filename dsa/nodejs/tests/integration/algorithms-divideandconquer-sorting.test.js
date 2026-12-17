// Integration: the divide-and-conquer lessons against the sorting lessons and brute force.
// quickselect(items, k) must equal sorted(items)[k - 1]; inversion counting must sort exactly like
// the sorting lesson's merge sort and count like the O(n^2) definition; closest pair must equal
// the all-pairs minimum.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { quickselect } from '../../algorithms/divideandconquer/quickselect/quickselect.js';
import { mergeSortCountInversions } from '../../algorithms/divideandconquer/mergesort/merge-sort-inversions.js';
import { closestPair } from '../../algorithms/divideandconquer/closestpair/closest-pair.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { quickSort } from '../../algorithms/sorting/quicksort/quick-sort.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

describe('divide and conquer versus sorting and brute force', () => {
  it('quickselect agrees with sorting for every k', () => {
    const random = mulberry32(31);
    for (let trial = 0; trial < 150; trial += 1) {
      const items = randomInts(random, randomInt(random, 1, 40), -20, 20);
      const sorted = quickSort(items);
      for (let k = 1; k <= items.length; k += 1) assert.equal(quickselect(items, k), sorted[k - 1], `items=${items} k=${k}`);
    }
  });

  it('inversion counting sorts like mergeSort and counts like the pair definition', () => {
    const random = mulberry32(5);
    for (let trial = 0; trial < 200; trial += 1) {
      const items = randomInts(random, randomInt(random, 0, 50), 0, 10);
      let brute = 0;
      for (let i = 0; i < items.length; i += 1) {
        for (let j = i + 1; j < items.length; j += 1) if (items[i] > items[j]) brute += 1;
      }
      assert.deepEqual(mergeSortCountInversions(items), { sorted: mergeSort(items), inversions: brute });
    }
  });

  it('closestPair equals the all-pairs minimum squared distance', () => {
    const random = mulberry32(123);
    for (let trial = 0; trial < 200; trial += 1) {
      const n = randomInt(random, 2, 60);
      const points = Array.from({ length: n }, () => [randomInt(random, -50, 50), randomInt(random, -50, 50)]);
      let best = Infinity;
      for (let i = 0; i < n; i += 1) {
        for (let j = i + 1; j < n; j += 1) {
          best = Math.min(best, (points[i][0] - points[j][0]) ** 2 + (points[i][1] - points[j][1]) ** 2);
        }
      }
      assert.equal(closestPair(points), best, JSON.stringify(points));
    }
  });
});
