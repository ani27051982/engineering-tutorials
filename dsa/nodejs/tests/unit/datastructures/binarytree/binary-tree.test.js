// Unit tests for datastructures/binarytree: BinaryTree in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinaryTree } from '../../../../datastructures/binarytree/binary-tree.js';

//        1
//      /   \
//     2     3
//    / \     \
//   4   5     6
//      /
//     7
const SAMPLE = [1, 2, 3, 4, 5, null, 6, null, null, 7];

describe('BinaryTree construction', () => {
  it('builds the empty tree from [], [null] and all-null lists', () => {
    for (const levelOrder of [[], [null], [null, null, null]]) {
      const tree = new BinaryTree(levelOrder);
      assert.equal(tree.size(), 0);
      assert.equal(tree.height(), 0);
      assert.deepEqual(tree.toLevelOrder(), []);
    }
    assert.equal(new BinaryTree().size(), 0);
  });

  it('rejects values that would have no parent', () => {
    assert.throws(() => new BinaryTree([null, 1]), RangeError);
    assert.throws(() => new BinaryTree([1, null, null, 5]), RangeError);
    assert.throws(() => new BinaryTree([1, 2, null, null, null, 3]), RangeError);
  });

  it('treats missing trailing entries as null and canonicalises the encoding', () => {
    const tree = new BinaryTree([1, 2, 3, null, null, null, null]);
    assert.deepEqual(tree.toLevelOrder(), [1, 2, 3]);
    assert.deepEqual(new BinaryTree(SAMPLE).toLevelOrder(), SAMPLE);
  });
});

describe('BinaryTree traversals', () => {
  const tree = new BinaryTree(SAMPLE);

  it('size and height', () => {
    assert.equal(tree.size(), 7);
    assert.equal(tree.height(), 4);
    assert.equal(new BinaryTree([42]).height(), 1);
  });

  it('recursive and iterative depth-first orders agree', () => {
    assert.deepEqual(tree.preorder(), [1, 2, 4, 5, 7, 3, 6]);
    assert.deepEqual(tree.inorder(), [4, 2, 7, 5, 1, 3, 6]);
    assert.deepEqual(tree.postorder(), [4, 7, 5, 2, 6, 3, 1]);
    assert.deepEqual(tree.preorderIterative(), tree.preorder());
    assert.deepEqual(tree.inorderIterative(), tree.inorder());
    assert.deepEqual(tree.postorderIterative(), tree.postorder());
  });

  it('level order lists the levels top-down', () => {
    assert.deepEqual(tree.levelOrder(), [[1], [2, 3], [4, 5, 6], [7]]);
    assert.deepEqual(new BinaryTree([]).levelOrder(), []);
  });

  it('iterative traversals survive a 50,000-level degenerate tree', () => {
    // Right spine: [0, null, 1, null, 2, ...]. Recursion this deep would overflow the stack.
    const n = 50_000;
    const levelOrder = [0];
    for (let i = 1; i < n; i += 1) levelOrder.push(null, i);
    const deep = new BinaryTree(levelOrder);
    assert.equal(deep.height(), n);
    assert.equal(deep.size(), n);
    assert.equal(deep.inorderIterative().length, n);
    assert.equal(deep.postorderIterative()[0], n - 1);
    assert.equal(deep.lca(n - 1, n - 2), n - 2);
  });
});

describe('BinaryTree mirror and LCA', () => {
  it('mirror swaps every left/right pair in place; twice restores it', () => {
    const tree = new BinaryTree(SAMPLE);
    tree.mirror();
    assert.deepEqual(tree.toLevelOrder(), [1, 3, 2, 6, null, 5, 4, null, null, null, 7]);
    assert.deepEqual(tree.inorder(), [6, 3, 1, 5, 7, 2, 4]);
    tree.mirror();
    assert.deepEqual(tree.toLevelOrder(), SAMPLE);
  });

  it('lca follows the "a node is its own ancestor" rule', () => {
    const tree = new BinaryTree(SAMPLE);
    assert.equal(tree.lca(4, 7), 2);
    assert.equal(tree.lca(7, 6), 1);
    assert.equal(tree.lca(5, 7), 5);
    assert.equal(tree.lca(3, 3), 3);
    assert.throws(() => tree.lca(1, 100), RangeError);
    assert.throws(() => new BinaryTree([]).lca(1, 1), RangeError);
  });

  it('with duplicates, lca uses the first preorder occurrence', () => {
    //     1
    //    / \
    //   2   2
    //  /     \
    // 3       4
    const tree = new BinaryTree([1, 2, 2, 3, null, null, 4]);
    assert.equal(tree.lca(2, 3), 2);
    assert.equal(tree.lca(2, 4), 1); // the first 2 is the LEFT one
  });
});
