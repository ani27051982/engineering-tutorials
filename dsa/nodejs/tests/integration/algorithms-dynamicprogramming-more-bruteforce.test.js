// Integration: the newer DP lessons (LIS, edit distance, matrix chain) and the greedy lessons
// cross-checked against brute force on small seeded inputs.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { lisLength, lisSequence } from '../../algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence.js';
import { editDistance } from '../../algorithms/dynamicprogramming/editdistance/edit-distance.js';
import { matrixChain } from '../../algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js';
import { knapsack } from '../../algorithms/dynamicprogramming/knapsack/knapsack.js';
import { fractionalKnapsack } from '../../algorithms/greedy/fractionalknapsack/fractional-knapsack.js';
import { activitySelection } from '../../algorithms/greedy/activityselection/activity-selection.js';
import { bitmaskSubsets } from '../../algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

/** Lexicographic comparison of two index lists of equal length: negative when `a` comes first. */
function compareIndexLists(a, b) {
  for (let i = 0; i < a.length; i += 1) if (a[i] !== b[i]) return a[i] - b[i];
  return 0;
}

/**
 * Brute-force canonical LIS: try every index subset, keep the longest strictly increasing ones
 * and pick the lexicographically smallest index list.
 * @returns {number[]} values of the canonical LIS
 */
function bruteLis(nums) {
  /** @type {number[]} */
  let best = [];
  for (const subset of bitmaskSubsets(nums.map((_, i) => i))) {
    const increasing = subset.every((idx, p) => p === 0 || nums[subset[p - 1]] < nums[idx]);
    if (!increasing) continue;
    if (subset.length > best.length || (subset.length === best.length && compareIndexLists(subset, best) < 0)) best = subset;
  }
  return best.map((i) => nums[i]);
}

/** Plain recursive Levenshtein distance (exponential; tiny strings only). */
function bruteEdit(a, b) {
  if (a.length === 0) return b.length;
  if (b.length === 0) return a.length;
  return Math.min(
    bruteEdit(a.slice(1), b) + 1,
    bruteEdit(a, b.slice(1)) + 1,
    bruteEdit(a.slice(1), b.slice(1)) + (a[0] === b[0] ? 0 : 1),
  );
}

/** Every parenthesization tried recursively, first minimal split kept: same tie-break, no table. */
function bruteChain(dims, i, j) {
  if (i === j) return { cost: 0, parenthesization: `A${i}` };
  let best = null;
  for (let k = i; k < j; k += 1) {
    const left = bruteChain(dims, i, k);
    const right = bruteChain(dims, k + 1, j);
    const cost = left.cost + right.cost + dims[i - 1] * dims[k] * dims[j];
    if (best === null || cost < best.cost) best = { cost, parenthesization: `(${left.parenthesization}${right.parenthesization})` };
  }
  return best;
}

describe('newer DP lessons versus brute force', () => {
  it('lisLength and lisSequence match exhaustive search', () => {
    const random = mulberry32(17);
    for (let trial = 0; trial < 150; trial += 1) {
      const nums = randomInts(random, randomInt(random, 0, 10), 0, 6);
      const brute = bruteLis(nums);
      assert.equal(lisLength(nums), brute.length, `nums=${nums}`);
      assert.deepEqual(lisSequence(nums), brute, `nums=${nums}`);
    }
  });

  it('editDistance matches the plain recursion', () => {
    const random = mulberry32(23);
    const word = () => Array.from({ length: randomInt(random, 0, 5) }, () => 'abc'[randomInt(random, 0, 2)]).join('');
    for (let trial = 0; trial < 200; trial += 1) {
      const a = word();
      const b = word();
      assert.equal(editDistance(a, b), bruteEdit(a, b), `${a} / ${b}`);
    }
  });

  it('matrixChain matches trying every parenthesization', () => {
    const random = mulberry32(29);
    for (let trial = 0; trial < 150; trial += 1) {
      const dims = randomInts(random, randomInt(random, 2, 7), 1, 6);
      assert.deepEqual(matrixChain(dims), bruteChain(dims, 1, dims.length - 1), `dims=${dims}`);
    }
  });
});

describe('greedy lessons versus brute force', () => {
  it('fractionalKnapsack is never below the 0/1 knapsack optimum and equals it when all fits', () => {
    const random = mulberry32(37);
    for (let trial = 0; trial < 200; trial += 1) {
      const n = randomInt(random, 0, 7);
      const weights = randomInts(random, n, 1, 10);
      const values = randomInts(random, n, 0, 20);
      const capacity = randomInt(random, 0, 30);
      const fractional = fractionalKnapsack(weights, values, capacity);
      const whole = knapsack(weights, values, capacity);
      assert.ok(fractional >= whole - 1e-9, `fractional ${fractional} < 0/1 ${whole}`);
      if (weights.reduce((a, b) => a + b, 0) <= capacity) assert.ok(Math.abs(fractional - whole) <= 1e-9);
    }
  });

  it('activitySelection picks as many activities as the best compatible subset', () => {
    const random = mulberry32(43);
    for (let trial = 0; trial < 150; trial += 1) {
      const activities = Array.from({ length: randomInt(random, 0, 9) }, () => {
        const start = randomInt(random, 0, 10);
        return [start, start + randomInt(random, 0, 4)];
      });
      const compatible = (set) => {
        const sorted = [...set].sort((p, q) => p[1] - q[1] || p[0] - q[0]);
        return sorted.every((act, i) => i === 0 || act[0] >= sorted[i - 1][1]);
      };
      const best = Math.max(0, ...bitmaskSubsets(activities).filter(compatible).map((s) => s.length));
      const chosen = activitySelection(activities);
      assert.equal(chosen.length, best, JSON.stringify(activities));
      assert.ok(compatible(chosen.map((i) => activities[i])));
    }
  });
});
