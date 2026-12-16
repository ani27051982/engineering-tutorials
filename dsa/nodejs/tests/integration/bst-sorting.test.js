// Integration 2 and 6: the BST agrees with merge sort and with removeDuplicates.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';
import { mergeSort } from '../../algorithms/sorting/sorting.js';
import { removeDuplicates } from '../../algorithms/twopointers/two-pointers.js';
import { mulberry32, randomInts } from '../helpers/random.js';

describe('BST and sorting', () => {
  const random = mulberry32(7);
  const inputs = [[], [3], [2, 2, 2], ...Array.from({ length: 25 }, () => randomInts(random, 30, 0, 25))];

  it('in-order traversal equals merge sort of the distinct inserted values', () => {
    for (const xs of inputs) {
      const tree = BinarySearchTree.from(xs);
      assert.deepEqual(tree.inorder(), mergeSort([...new Set(xs)]));
      assert.equal(tree.size(), new Set(xs).size);
    }
  });

  it('removeDuplicates(mergeSort(xs)) equals the BST in-order of xs', () => {
    for (const xs of inputs) {
      assert.deepEqual(removeDuplicates(mergeSort(xs)), BinarySearchTree.from(xs).inorder());
    }
  });

  it('stays sorted while random values are removed', () => {
    const xs = randomInts(random, 50, 0, 40);
    const tree = BinarySearchTree.from(xs);
    for (const x of xs.slice(0, 25)) {
      tree.remove(x);
      const inorder = tree.inorder();
      assert.deepEqual(inorder, mergeSort(inorder));
      assert.equal(tree.contains(x), false);
    }
  });
});
