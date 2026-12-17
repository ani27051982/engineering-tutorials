// DS integration: AVL and red-black trees give the same in-order traversal as the
// unbalanced BST lesson on the same seeded operations, while staying balanced.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AvlTree } from '../../datastructures/balancedtree/avl-tree.js';
import { RedBlackTree } from '../../datastructures/balancedtree/red-black-tree.js';
import { BinarySearchTree } from '../../datastructures/binarysearchtree/binary-search-tree.js';
import { mulberry32, randomInt } from '../helpers/random.js';

describe('DS balanced trees + BST', () => {
  it('same answers as the BST for every insert/remove/contains, same in-order', () => {
    const random = mulberry32(2025);
    const trees = [new BinarySearchTree(), new AvlTree(), new RedBlackTree()];
    for (let step = 0; step < 4000; step += 1) {
      const x = randomInt(random, -200, 200);
      const op = random() < 0.6 ? 'insert' : random() < 0.5 ? 'remove' : 'contains';
      const [bst, avl, rb] = trees.map((tree) => tree[op](x));
      assert.equal(avl, bst, `${op}(${x}) at step ${step}`);
      assert.equal(rb, bst, `${op}(${x}) at step ${step}`);
      if (step % 200 === 0) {
        const inorder = trees[0].inorder();
        assert.deepEqual(trees[1].inorder(), inorder);
        assert.deepEqual(trees[2].inorder(), inorder);
        assert.equal(trees[1].validate(), true);
        assert.equal(trees[2].validate(), true);
      }
    }
    assert.equal(trees[1].size(), trees[0].size());
    assert.equal(trees[2].size(), trees[0].size());
    assert.equal(trees[1].min(), trees[0].min());
    assert.equal(trees[2].max(), trees[0].max());
  });

  it('on sorted input the BST degenerates while both balanced trees stay logarithmic', () => {
    const n = 1500;
    const trees = [new BinarySearchTree(), new AvlTree(), new RedBlackTree()];
    for (let x = 0; x < n; x += 1) for (const tree of trees) tree.insert(x);
    const expected = Array.from({ length: n }, (_, i) => i);
    for (const tree of trees) assert.deepEqual(tree.inorder(), expected);
    assert.equal(trees[0].height(), n);
    assert.ok(trees[1].height() < 1.4405 * Math.log2(n + 2) - 0.3277);
    assert.ok(trees[2].height() <= 2 * Math.log2(n + 1));
  });
});
