// Named regression tests for the binary tree (contract section 6).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { BinaryTree } from '../../datastructures/binarytree/binary-tree.js';

describe('DS binary tree: known bugs', () => {
  it('binary_tree_null_nodes_do_not_take_children', () => {
    // Broken version: the builder also queues null "nodes", so 3 lands under the missing left child.
    const tree = new BinaryTree([1, null, 2, 3]);
    assert.deepEqual(tree.levelOrder(), [[1], [2], [3]]);
    assert.deepEqual(tree.preorder(), [1, 2, 3]);
    assert.deepEqual(tree.inorder(), [1, 3, 2]);
    assert.deepEqual(tree.toLevelOrder(), [1, null, 2, 3]);
  });

  it('postorder_iterative_visits_right_subtree_before_parent', () => {
    // Broken version: emits a node as soon as its left subtree is done.
    const tree = new BinaryTree([1, 2, 3, 4, 5, null, 6, null, null, 7]);
    assert.deepEqual(tree.postorderIterative(), [4, 7, 5, 2, 6, 3, 1]);
    assert.deepEqual(tree.postorderIterative(), tree.postorder());
  });

  it('lca_missing_value_is_error_not_the_other_node', () => {
    // Broken version: the one-pass recursive LCA returns 4 when 99 is not in the tree.
    const tree = new BinaryTree([1, 2, 3, 4, 5]);
    assert.throws(() => tree.lca(4, 99), RangeError);
    assert.throws(() => tree.lca(99, 4), RangeError);
    assert.equal(tree.lca(4, 5), 2);
    assert.equal(tree.lca(2, 4), 2);
    assert.equal(tree.lca(4, 3), 1);
  });
});
