// Unit tests for datastructures/binarysearchtree: BinarySearchTree in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinarySearchTree } from '../../../../datastructures/binarysearchtree/binary-search-tree.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';

const build = () => BinarySearchTree.from([50, 30, 70, 20, 40, 60, 80, 65]);

describe('BinarySearchTree', () => {
  it('empty tree: size 0, height 0, no min/max', () => {
    const t = new BinarySearchTree();
    assert.equal(t.size(), 0);
    assert.equal(t.height(), 0);
    assert.deepEqual(t.inorder(), []);
    assert.throws(() => t.min(), EmptyCollectionError);
    assert.throws(() => t.max(), EmptyCollectionError);
    assert.equal(t.remove(1), false);
  });

  it('insert rejects duplicates', () => {
    const t = new BinarySearchTree();
    assert.equal(t.insert(5), true);
    assert.equal(t.insert(5), false);
    assert.equal(t.size(), 1);
  });

  it('traversals, min, max, height and contains', () => {
    const t = build();
    assert.deepEqual(t.inorder(), [20, 30, 40, 50, 60, 65, 70, 80]);
    assert.deepEqual(t.preorder(), [50, 30, 20, 40, 70, 60, 65, 80]);
    assert.equal(t.min(), 20);
    assert.equal(t.max(), 80);
    assert.equal(t.height(), 4);
    assert.equal(t.contains(65), true);
    assert.equal(t.contains(66), false);
  });

  it('removes a leaf', () => {
    const t = build();
    assert.equal(t.remove(20), true);
    assert.deepEqual(t.preorder(), [50, 30, 40, 70, 60, 65, 80]);
  });

  it('removes a node with one child', () => {
    const t = build();
    assert.equal(t.remove(60), true);
    assert.deepEqual(t.preorder(), [50, 30, 20, 40, 70, 65, 80]);
  });

  it('removes the root with two children using the in-order successor', () => {
    const t = build();
    assert.equal(t.remove(50), true);
    assert.deepEqual(t.preorder(), [60, 30, 20, 40, 70, 65, 80]);
    assert.equal(t.size(), 7);
  });

  it('remove of a missing value returns false and keeps size', () => {
    const t = build();
    assert.equal(t.remove(999), false);
    assert.equal(t.size(), 8);
  });

  it('sorted inserts degenerate into a path (height = n)', () => {
    const t = BinarySearchTree.from([1, 2, 3, 4, 5, 6]);
    assert.equal(t.height(), 6);
  });
});
