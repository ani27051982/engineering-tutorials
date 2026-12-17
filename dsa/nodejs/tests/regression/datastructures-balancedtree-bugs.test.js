// Named regression tests for the AVL and red-black trees (contract section 7).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AvlTree } from '../../datastructures/balancedtree/avl-tree.js';
import { RedBlackTree } from '../../datastructures/balancedtree/red-black-tree.js';

describe('DS balanced trees: known bugs', () => {
  it('avl_remove_with_balanced_child_uses_single_rotation', () => {
    // Broken version: treats a right child with balance 0 as the RL case (double rotation),
    // giving the shape [3, 2, 4, 5] instead of the single rotation's [4, 2, 3, 5].
    const tree = AvlTree.from([2, 1, 4, 3, 5]);
    assert.equal(tree.remove(1), true);
    assert.deepEqual(tree.preorder(), [4, 2, 3, 5]);
    assert.equal(tree.validate(), true);
  });

  it('avl_height_updated_after_rotation_bottom_up', () => {
    // Broken version: updates the new subtree root before the demoted node, so the stored
    // heights are stale and later rebalancing decisions go wrong.
    const tree = new AvlTree();
    for (let x = 1; x <= 1023; x += 1) tree.insert(x);
    assert.equal(tree.validate(), true);
    assert.equal(tree.height(), 10); // 1023 sorted inserts give a perfect tree
    for (let x = 1; x <= 1023; x += 2) tree.remove(x);
    assert.equal(tree.validate(), true);
  });

  it('rb_delete_fixup_handles_nil_x_with_parent', () => {
    // Broken version: using null for leaves, x = null after deleting a black leaf, and
    // x.parent (needed to find the sibling) crashes or the fix-up is skipped.
    const tree = RedBlackTree.from([10, 5, 15, 3, 7, 12, 20]);
    tree.remove(3);
    tree.remove(7); // 5 is now a black node with two nil children...
    assert.equal(tree.remove(5), true); // ...deleting it starts the fix-up at x = nil
    assert.equal(tree.validate(), true);
    assert.deepEqual(tree.inorder(), [10, 12, 15, 20]);
    assert.deepEqual(tree.preorderColors(), [[15, 'B'], [10, 'B'], [12, 'R'], [20, 'B']]);
  });

  it('rb_root_is_recoloured_black_after_insert_fixup', () => {
    // Broken version: forgets the final "root.color = BLACK"; case 1 can leave a red root.
    const tree = new RedBlackTree();
    tree.insert(1);
    assert.deepEqual(tree.preorderColors(), [[1, 'B']]);
    tree.insert(2);
    tree.insert(3); // rotation at the root
    tree.insert(4); // case 1 recolours up to the root
    assert.equal(tree.preorderColors()[0][1], 'B');
    assert.equal(tree.validate(), true);
    assert.equal(tree.blackHeight(), 2);
  });
});
