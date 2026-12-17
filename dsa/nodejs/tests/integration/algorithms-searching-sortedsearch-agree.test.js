// Integration: every sorted-array search (jump, interpolation, exponential, linear) agrees
// with binary search on seeded random sorted arrays produced by the sorting lessons, ternary
// search finds peaks built from sorted halves, and binary search on the answer agrees with
// brute force over the answer range.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  binarySearch, jumpSearch, interpolationSearch, exponentialSearch, linearSearch, ternarySearch,
  shipWithinDays, minEatingSpeed,
} from '../../algorithms/searching/index.js';
import { timSort } from '../../algorithms/sorting/timsort/tim-sort.js';
import { radixSort } from '../../algorithms/sorting/radixsort/radix-sort.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

describe('sorted searches agree with binary search', () => {
  const random = mulberry32(5);

  it('on random sorted arrays with duplicates, for hits and misses', () => {
    for (let round = 0; round < 60; round += 1) {
      const sort = round % 2 === 0 ? timSort : radixSort;
      const sorted = sort(randomInts(random, randomInt(random, 0, 80), -40, 40));
      for (let target = -45; target <= 45; target += 1) {
        const expected = binarySearch(sorted, target);
        assert.equal(jumpSearch(sorted, target), expected, `jump ${target}`);
        assert.equal(interpolationSearch(sorted, target), expected, `interpolation ${target}`);
        assert.equal(exponentialSearch(sorted, target), expected, `exponential ${target}`);
        assert.equal(linearSearch(sorted, target), expected, `linear ${target}`);
      }
    }
  });

  it('on wide-range arrays (values up to ±10^9)', () => {
    for (let round = 0; round < 20; round += 1) {
      const values = randomInts(random, randomInt(random, 1, 60), -1e9, 1e9);
      const sorted = timSort(values);
      for (const target of [...values, 0, 1e9 + 1, -1e9 - 1]) {
        const expected = binarySearch(sorted, target);
        assert.equal(jumpSearch(sorted, target), expected);
        assert.equal(interpolationSearch(sorted, target), expected);
        assert.equal(exponentialSearch(sorted, target), expected);
      }
    }
  });

  it('ternary search finds the peak of a unimodal array built from two sorted halves', () => {
    for (let round = 0; round < 40; round += 1) {
      const distinct = [...new Set(randomInts(random, randomInt(random, 1, 50), 0, 1000))];
      const sorted = timSort(distinct);
      const peak = /** @type {number} */ (sorted.pop());
      const left = sorted.filter((_, i) => i % 2 === 0);
      const right = sorted.filter((_, i) => i % 2 === 1).reverse();
      assert.equal(ternarySearch([...left, peak, ...right]), left.length);
    }
  });
});

describe('binary search on the answer agrees with brute force', () => {
  const random = mulberry32(17);

  it('shipWithinDays equals the first feasible capacity found by a linear scan', () => {
    for (let round = 0; round < 30; round += 1) {
      const weights = randomInts(random, randomInt(random, 1, 8), 1, 9);
      const days = randomInt(random, 1, weights.length);
      let capacity = Math.max(...weights);
      for (;;) {
        let used = 1;
        let load = 0;
        for (const w of weights) {
          if (load + w > capacity) {
            used += 1;
            load = 0;
          }
          load += w;
        }
        if (used <= days) break;
        capacity += 1;
      }
      assert.equal(shipWithinDays(weights, days), capacity);
    }
  });

  it('minEatingSpeed equals the first fast-enough speed found by a linear scan', () => {
    for (let round = 0; round < 30; round += 1) {
      const piles = randomInts(random, randomInt(random, 1, 6), 1, 30);
      const h = randomInt(random, piles.length, piles.length * 4);
      let speed = 1;
      while (piles.reduce((sum, p) => sum + Math.ceil(p / speed), 0) > h) speed += 1;
      assert.equal(minEatingSpeed(piles, h), speed);
    }
  });
});
