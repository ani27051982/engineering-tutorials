// Named regression tests for bugs that are easy to (re)introduce in the newer DP lessons
// (LIS, edit distance, matrix chain) and in the 0/1 knapsack. The test name says which bug; the comment says what the
// broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { knapsack } from '../../algorithms/dynamicprogramming/knapsack/knapsack.js';
import { lisLength, lisSequence } from '../../algorithms/dynamicprogramming/longestincreasingsubsequence/longest-increasing-subsequence.js';
import { editDistance } from '../../algorithms/dynamicprogramming/editdistance/edit-distance.js';
import { matrixChain } from '../../algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js';

it('lisLength is strictly increasing: [7, 7, 7, 7] gives 1', () => {
  // Broken version: upper bound (bisect_right) in patience sorting lets equal values extend: 4.
  assert.equal(lisLength([7, 7, 7, 7]), 1);
  assert.deepEqual(lisSequence([7, 7, 7, 7]), [7]);
});

it('lisSequence returns the index-lexicographically smallest LIS, not the patience-pile one', () => {
  // Broken version: rebuilding from patience piles returns [2, 3, 7, 18].
  assert.deepEqual(lisSequence([10, 9, 2, 5, 3, 7, 101, 18]), [2, 5, 7, 101]);
});

it('editDistance initialises the first row and column (one empty string)', () => {
  // Broken version: borders left at 0, so distances to "" came out 0.
  assert.equal(editDistance('', 'abc'), 3);
  assert.equal(editDistance('abcd', ''), 4);
});

it('editDistance charges 1 per substitution and is case-sensitive', () => {
  // Broken versions: substitution cost 2 (gave 2), or toLowerCase (gave 0).
  assert.equal(editDistance('A', 'a'), 1);
});

it('matrixChain uses dims[k] as the shared dimension of split k', () => {
  // Broken version: dims[k + 1] (off by one between matrix and dimension index) mis-costs splits.
  assert.deepEqual(matrixChain([10, 30, 5, 60]), { cost: 4500, parenthesization: '((A1A2)A3)' });
});

it('matrixChain keeps the FIRST minimising split on ties', () => {
  // Broken version: `<=` in the k loop keeps the last split: "((A1A2)A3)".
  assert.equal(matrixChain([10, 10, 10, 10]).parenthesization, '(A1(A2A3))');
  assert.equal(matrixChain([2, 2, 2, 2, 2]).parenthesization, '(A1(A2(A3A4)))');
});

it('knapsack totals go past 32 bits', () => {
  // Broken version: a 32-bit table (`| 0`, Int32Array) wraps the sum and answers 2000000000.
  assert.equal(knapsack([1, 1], [2_000_000_000, 2_000_000_000], 2), 4_000_000_000);
});

it('matrixChain never picks a split whose cost overflowed', () => {
  // Broken version: 64-bit integers wrap the 2^66 of A2A3 to 0, so the worst order looks cheapest.
  assert.deepEqual(matrixChain([1, 4_194_304, 4_194_304, 4_194_304]), { cost: 35_184_372_088_832, parenthesization: '((A1A2)A3)' });
});
