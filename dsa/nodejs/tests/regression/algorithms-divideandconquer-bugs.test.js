// Named regression tests for the divide-and-conquer lessons. The test name says which bug; the
// comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { mergeSortCountInversions } from '../../algorithms/divideandconquer/mergesort/merge-sort-inversions.js';
import { quickselect } from '../../algorithms/divideandconquer/quickselect/quickselect.js';
import { closestPair } from '../../algorithms/divideandconquer/closestpair/closest-pair.js';
import { strassen } from '../../algorithms/divideandconquer/strassen/strassen.js';

it('mergeSortCountInversions does not count equal values', () => {
  // Broken version: `<` in the merge took ties from the right and counted 6.
  assert.equal(mergeSortCountInversions([2, 2, 2, 2]).inversions, 0);
});

it('mergeSortCountInversions adds all remaining left values at once', () => {
  // Broken version: `+= 1` per right pick gave 3 for [4, 5, 6, 1, 2, 3] instead of 9.
  assert.equal(mergeSortCountInversions([4, 5, 6, 1, 2, 3]).inversions, 9);
});

it('quickselect treats k as 1-based', () => {
  // Broken version: 0-based k returned the second smallest for k = 1.
  assert.equal(quickselect([5, 1, 4], 1), 1);
  assert.equal(quickselect([5, 1, 4], 3), 5);
});

it('quickselect terminates on 10,000 equal values', () => {
  // Broken version: a Hoare-style partition that never moved on equal keys looped forever.
  assert.equal(quickselect(new Array(10_000).fill(4), 5_000), 4);
});

it('closestPair finds a pair that straddles the split line', () => {
  // Broken version: comparing only within each half missed the pair (3, 0)-(4, 0).
  assert.equal(closestPair([[0, 0], [1, 10], [3, 0], [4, 0], [6, 10], [9, 0]]), 1);
});

it('closestPair returns the squared distance as an exact integer', () => {
  // Broken version: Math.sqrt returned 5 (or 1.4142... for [1, 1]).
  assert.equal(closestPair([[0, 0], [3, 4]]), 25);
  assert.equal(closestPair([[0, 0], [1, 1]]), 2);
});

it('strassen strips the zero padding', () => {
  // Broken version: a 3x3 product came back as 4x4.
  const a = [[1, 2, 3], [4, 5, 6], [7, 8, 9]];
  const id = [[1, 0, 0], [0, 1, 0], [0, 0, 1]];
  assert.deepEqual(strassen(a, id), a);
  assert.deepEqual(strassen([[1, 2, 3]], [[1], [2], [3]]), [[14]]);
});

it('strassen computes C22 = M1 - M2 + M3 + M6', () => {
  // Broken version: a sign error in C22 changed only the bottom-right entry.
  assert.deepEqual(strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]), [[19, 22], [43, 50]]);
});
