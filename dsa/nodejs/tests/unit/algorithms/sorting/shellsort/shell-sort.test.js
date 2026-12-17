// Unit tests for algorithms/sorting/shellsort.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { shellSort } from '../../../../../algorithms/sorting/shellsort/shell-sort.js';
import { describeSortContract } from '../../../../helpers/sorting-contract.js';
import { mulberry32, randomInts } from '../../../../helpers/random.js';

describeSortContract('shellSort', shellSort, { comparator: true });

describe('shellSort', () => {
  it('sorts the gap-3-then-1 example from the README', () => {
    assert.deepEqual(shellSort([9, 8, 7, 6, 5, 4]), [4, 5, 6, 7, 8, 9]);
  });
  it('agrees with the built-in sort on seeded random arrays of every length up to 64', () => {
    const random = mulberry32(7);
    for (let length = 0; length <= 64; length += 1) {
      const input = randomInts(random, length, -50, 50);
      assert.deepEqual(shellSort(input), [...input].sort((a, b) => a - b));
    }
  });
});
