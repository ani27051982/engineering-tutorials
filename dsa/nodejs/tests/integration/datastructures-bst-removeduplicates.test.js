// Integration 6: removeDuplicates(mergeSort(xs)) equals the BST in-order of xs.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { removeDuplicates } from '../../algorithms/twopointers/removeduplicates/remove-duplicates.js';
import { mulberry32, randomInts } from '../helpers/random.js';

describe('BST and two-pointer de-duplication', () => {
  const random = mulberry32(7);
  const inputs = [[], [3], [2, 2, 2], ...Array.from({ length: 25 }, () => randomInts(random, 30, 0, 25))];

  it('removeDuplicates(mergeSort(xs)) equals the BST in-order of xs', () => {
    for (const xs of inputs) {
      assert.deepEqual(removeDuplicates(mergeSort(xs)), BinarySearchTree.from(xs).inorder());
    }
  });
});
