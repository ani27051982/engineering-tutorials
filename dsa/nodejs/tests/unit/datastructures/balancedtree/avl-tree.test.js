// Unit tests for datastructures/balancedtree: AvlTree in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AvlTree } from '../../../../datastructures/balancedtree/avl-tree.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';
import { mulberry32, randomInt } from '../../../helpers/random.js';

/** AVL height bound: h < 1.4405 * log2(n + 2) - 0.3277. */
const avlBound = (n) => 1.4405 * Math.log2(n + 2) - 0.3277;

describe('AvlTree', () => {
  it('starts empty', () => {
    const tree = new AvlTree();
    assert.equal(tree.size(), 0);
    assert.equal(tree.height(), 0);
    assert.deepEqual(tree.inorder(), []);
    assert.equal(tree.validate(), true);
    assert.throws(() => tree.min(), EmptyCollectionError);
    assert.throws(() => tree.max(), EmptyCollectionError);
    assert.equal(tree.remove(1), false);
  });

  it('rejects duplicates', () => {
    const tree = AvlTree.from([5, 3]);
    assert.equal(tree.insert(5), false);
    assert.equal(tree.size(), 2);
  });

  it('all four insert rotations give a balanced root', () => {
    assert.deepEqual(AvlTree.from([3, 2, 1]).preorder(), [2, 1, 3]); // LL
    assert.deepEqual(AvlTree.from([1, 2, 3]).preorder(), [2, 1, 3]); // RR
    assert.deepEqual(AvlTree.from([3, 1, 2]).preorder(), [2, 1, 3]); // LR
    assert.deepEqual(AvlTree.from([1, 3, 2]).preorder(), [2, 1, 3]); // RL
  });

  it('removes leaves, one-child and two-children nodes (successor copy)', () => {
    const tree = AvlTree.from([50, 30, 70, 20, 40, 60, 80, 65]);
    assert.equal(tree.remove(20), true); // leaf
    assert.equal(tree.remove(60), true); // one child (65)
    assert.equal(tree.remove(50), true); // two children: successor 65
    assert.deepEqual(tree.inorder(), [30, 40, 65, 70, 80]);
    assert.equal(tree.preorder()[0], 65);
    assert.equal(tree.validate(), true);
    assert.equal(tree.contains(50), false);
    assert.equal(tree.min(), 30);
    assert.equal(tree.max(), 80);
  });

  it('stays within the AVL height bound on sorted input', () => {
    const tree = new AvlTree();
    for (let n = 1; n <= 2000; n += 1) {
      tree.insert(n);
      if (n % 100 === 0) assert.ok(tree.height() < avlBound(n), `height ${tree.height()} at n=${n}`);
    }
    assert.equal(tree.validate(), true);
  });

  it('keeps every invariant through seeded random inserts and removes', () => {
    const random = mulberry32(99);
    const tree = new AvlTree();
    const reference = new Set();
    for (let step = 0; step < 3000; step += 1) {
      const x = randomInt(random, 0, 300);
      if (random() < 0.6) {
        assert.equal(tree.insert(x), !reference.has(x));
        reference.add(x);
      } else {
        assert.equal(tree.remove(x), reference.delete(x));
      }
      if (step % 250 === 0) assert.equal(tree.validate(), true);
    }
    assert.equal(tree.validate(), true);
    assert.deepEqual(tree.inorder(), [...reference].sort((a, b) => a - b));
    assert.ok(tree.height() < avlBound(tree.size()));
  });
});
