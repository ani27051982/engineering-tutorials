// Integration: backtracking subsets and bitmask subsets produce the same power set (in different
// orders), permutations agree with a count and with N-Queens, and subset-based brute force agrees
// with three sum and sliding windows.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { subsets } from '../../algorithms/backtracking/subsets/subsets.js';
import { permutations } from '../../algorithms/backtracking/permutations/permutations.js';
import { nQueensSolutions } from '../../algorithms/backtracking/nqueens/n-queens.js';
import { bitmaskSubsets } from '../../algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js';
import { countSetBits } from '../../algorithms/bitmanipulation/countsetbits/count-set-bits.js';
import { threeSum } from '../../algorithms/twopointers/threesum/three-sum.js';
import { maxSumSubarray } from '../../algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

/** Canonical form of a list of lists: each inner list kept as is, the outer list sorted. */
const canonical = (lists) => lists.map((l) => JSON.stringify(l)).sort();

describe('subsets: backtracking versus bitmask', () => {
  it('produce the same multiset of subsets', () => {
    const random = mulberry32(3);
    for (let trial = 0; trial < 60; trial += 1) {
      const items = randomInts(random, randomInt(random, 0, 8), 0, 4);
      assert.deepEqual(canonical(subsets(items)), canonical(bitmaskSubsets(items)), JSON.stringify(items));
    }
  });

  it('mask m yields a subset of size countSetBits(m)', () => {
    const items = [10, 20, 30, 40, 50, 60];
    bitmaskSubsets(items).forEach((subset, mask) => assert.equal(subset.length, countSetBits(mask)));
  });
});

describe('backtracking cross-checks', () => {
  it('permutations of distinct items number n! and are all different', () => {
    for (let n = 0; n <= 6; n += 1) {
      const perms = permutations(Array.from({ length: n }, (_, i) => i));
      const factorial = Array.from({ length: n }, (_, i) => i + 1).reduce((a, b) => a * b, 1);
      assert.equal(perms.length, factorial);
      assert.equal(new Set(perms.map((p) => p.join())).size, factorial);
    }
  });

  it('N-Queens solutions are exactly the permutations with no shared diagonal', () => {
    for (let n = 0; n <= 7; n += 1) {
      const safe = permutations(Array.from({ length: n }, (_, i) => i)).filter((cols) => (
        cols.every((c, r) => cols.every((c2, r2) => r2 <= r || Math.abs(c - c2) !== r2 - r))
      ));
      assert.deepEqual(nQueensSolutions(n), safe, `n=${n}`);
    }
  });

  it('threeSum equals brute force over all 3-element subsets', () => {
    const random = mulberry32(41);
    for (let trial = 0; trial < 150; trial += 1) {
      const nums = randomInts(random, randomInt(random, 0, 9), -5, 5);
      const target = randomInt(random, -4, 4);
      const found = new Set();
      for (const s of bitmaskSubsets(nums)) {
        if (s.length === 3 && s[0] + s[1] + s[2] === target) found.add(JSON.stringify([...s].sort((x, y) => x - y)));
      }
      const brute = [...found].map((t) => JSON.parse(t)).sort((p, q) => p[0] - q[0] || p[1] - q[1] || p[2] - q[2]);
      assert.deepEqual(threeSum(nums, target), brute, `nums=${nums} target=${target}`);
    }
  });

  it('maxSumSubarray equals the best re-summed window', () => {
    const random = mulberry32(8);
    for (let trial = 0; trial < 150; trial += 1) {
      const nums = randomInts(random, randomInt(random, 1, 25), -10, 10);
      const k = randomInt(random, 1, nums.length);
      let best = -Infinity;
      for (let i = 0; i + k <= nums.length; i += 1) best = Math.max(best, nums.slice(i, i + k).reduce((a, b) => a + b, 0));
      assert.equal(maxSumSubarray(nums, k), best);
    }
  });
});
