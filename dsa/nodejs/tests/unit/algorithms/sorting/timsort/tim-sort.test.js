// Unit tests for algorithms/sorting/timsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { timSort, TIM_SORT_MIN_RUN } from '../../../../../algorithms/sorting/timsort/tim-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';
import { mulberry32, randomInts } from '../../../../helpers/random.js';

describeSortContract('timSort', timSort, { comparator: true, stable: true });

/** @param {[number, string]} a @param {[number, string]} b */
const byKey = (a, b) => a[0] - b[0];

describe('timSort', () => {
  it('uses a fixed minimum run of 32', () => assert.equal(TIM_SORT_MIN_RUN, 32));

  it('needs only n - 1 comparisons on sorted input (one natural run, no merge)', () => {
    let calls = 0;
    const sorted = Array.from({ length: 200 }, (_, i) => i);
    assert.deepEqual(timSort(sorted, (a, b) => { calls += 1; return a - b; }), sorted);
    assert.equal(calls, 199);
  });

  it('reverses a strictly descending run in one go', () => {
    const reversed = Array.from({ length: 200 }, (_, i) => 199 - i);
    assert.deepEqual(timSort(reversed), Array.from({ length: 200 }, (_, i) => i));
  });

  it('does not reverse a non-strict descending run (stability)', () => {
    const records = [[3, 'z'], [2, 'b'], [2, 'a'], [1, 'q']];
    assert.deepEqual(timSort(records, byKey), [[1, 'q'], [2, 'b'], [2, 'a'], [3, 'z']]);
  });

  it('merges many runs stably (seeded records, compared with the stable built-in sort)', () => {
    const random = mulberry32(99);
    for (const length of [33, 64, 65, 100, 257, 1000]) {
      const keys = randomInts(random, length, 0, 20);
      const records = keys.map((k, i) => [k, `t${i}`]);
      assert.deepEqual(timSort(records, byKey), [...records].sort(byKey));
    }
  });

  it('handles organ-pipe and sawtooth inputs', () => {
    const organ = [...Array.from({ length: 40 }, (_, i) => i), ...Array.from({ length: 40 }, (_, i) => 39 - i)];
    assert.deepEqual(timSort(organ), [...organ].sort((a, b) => a - b));
    const saw = Array.from({ length: 300 }, (_, i) => i % 37);
    assert.deepEqual(timSort(saw), [...saw].sort((a, b) => a - b));
  });
});
