// Unit tests for datastructures/balancedtree: RedBlackTree (CLRS) in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { RedBlackTree } from '../../../../datastructures/balancedtree/red-black-tree.js';
import { EmptyCollectionError } from '../../../../datastructures/errors.js';
import { mulberry32, randomInt } from '../../../helpers/random.js';

describe('RedBlackTree', () => {
  it('starts empty', () => {
    const tree = new RedBlackTree();
    assert.equal(tree.size(), 0);
    assert.equal(tree.height(), 0);
    assert.equal(tree.blackHeight(), 0);
    assert.deepEqual(tree.preorderColors(), []);
    assert.equal(tree.validate(), true);
    assert.throws(() => tree.min(), EmptyCollectionError);
    assert.throws(() => tree.max(), EmptyCollectionError);
    assert.equal(tree.remove(3), false);
  });

  it('a single node is a black root with black height 1', () => {
    const tree = RedBlackTree.from([7]);
    assert.deepEqual(tree.preorderColors(), [[7, 'B']]);
    assert.equal(tree.blackHeight(), 1);
    assert.equal(tree.insert(7), false);
  });

  it('insert cases: recolour, inner-child rotation, outer-child rotation', () => {
    // 10, 20, 30: outer child (case 3 mirror) -> rotate left at the root.
    assert.deepEqual(RedBlackTree.from([10, 20, 30]).preorderColors(), [[20, 'B'], [10, 'R'], [30, 'R']]);
    // 30, 10, 20: inner child (case 2) then case 3.
    assert.deepEqual(RedBlackTree.from([30, 10, 20]).preorderColors(), [[20, 'B'], [10, 'R'], [30, 'R']]);
    // red uncle (case 1): parent and uncle turn black, the root stays black.
    assert.deepEqual(RedBlackTree.from([20, 10, 30, 5]).preorderColors(), [[20, 'B'], [10, 'B'], [5, 'R'], [30, 'B']]);
  });

  it('remove of a node with two children uses the successor, which takes its colour', () => {
    const tree = RedBlackTree.from([20, 10, 30, 25, 35]);
    assert.equal(tree.remove(20), true);
    assert.deepEqual(tree.inorder(), [10, 25, 30, 35]);
    assert.deepEqual(tree.preorderColors()[0], [25, 'B']);
    assert.equal(tree.validate(), true);
  });

  it('height <= 2 log2(n + 1) on sorted input', () => {
    const tree = new RedBlackTree();
    for (let n = 1; n <= 2000; n += 1) {
      tree.insert(n);
      if (n % 100 === 0) assert.ok(tree.height() <= 2 * Math.log2(n + 1), `height ${tree.height()} at n=${n}`);
    }
    assert.equal(tree.validate(), true);
    assert.equal(tree.min(), 1);
    assert.equal(tree.max(), 2000);
  });

  it('keeps every invariant through seeded random inserts and removes', () => {
    const random = mulberry32(4242);
    const tree = new RedBlackTree();
    const reference = new Set();
    for (let step = 0; step < 3000; step += 1) {
      const x = randomInt(random, 0, 300);
      if (random() < 0.55) {
        assert.equal(tree.insert(x), !reference.has(x));
        reference.add(x);
      } else {
        assert.equal(tree.remove(x), reference.delete(x));
      }
      if (step % 250 === 0) assert.equal(tree.validate(), true);
    }
    assert.equal(tree.validate(), true);
    assert.equal(tree.size(), reference.size);
    assert.deepEqual(tree.inorder(), [...reference].sort((a, b) => a - b));
    for (const x of reference) assert.equal(tree.contains(x), true);
  });

  it('removing everything leaves a valid empty tree', () => {
    const tree = RedBlackTree.from([5, 1, 9, 3, 7, 2, 8]);
    for (const x of [5, 1, 9, 3, 7, 2, 8]) assert.equal(tree.remove(x), true);
    assert.equal(tree.size(), 0);
    assert.equal(tree.validate(), true);
    tree.insert(4);
    assert.deepEqual(tree.preorderColors(), [[4, 'B']]);
  });
});
