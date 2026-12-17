// Named regression tests for ALGORITHM bugs that are easy to reintroduce.
// The test name says which bug; the comment says what the broken version did.
// A new lesson adds its own named bugs in its own file (algorithms-<category>-<algorithm>-bugs.test.js).
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { quickSort } from '../../algorithms/sorting/quicksort/quick-sort.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { binarySearch } from '../../algorithms/searching/binarysearch/binary-search.js';

it('quickSort does not overflow the stack on 10,000 already-sorted elements', () => {
  // Broken version: first-element pivot + recursing on both sides = 10,000 nested calls.
  const sorted = Array.from({ length: 10_000 }, (_, i) => i);
  assert.deepEqual(quickSort(sorted), sorted);
  assert.deepEqual(quickSort([...sorted].reverse()), sorted);
});

it('quickSort stays fast on 50,000 equal elements (three-way partition)', () => {
  // Broken version: a two-way partition puts every equal key on one side, O(n^2) and n-deep.
  const same = new Array(50_000).fill(7);
  assert.deepEqual(quickSort(same), same);
});

it('binarySearch returns the leftmost duplicate, not just any match', () => {
  // Broken version: returns as soon as a[mid] === target, which is the middle copy here.
  assert.equal(binarySearch([2, 2, 2, 2, 2, 2, 2], 2), 0);
});

it('mergeSort does not mutate a frozen input', () => {
  assert.deepEqual(mergeSort(Object.freeze([3, 2, 1])), [1, 2, 3]);
});
