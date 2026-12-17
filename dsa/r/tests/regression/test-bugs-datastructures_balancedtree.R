# Regression: named bugs in the AVL and red-black trees (contract section 7).
#
# Author: Animesh Kumar Dubey

test_that("avl_remove_with_balanced_child_uses_single_rotation", {
  # After removing 1, node 2 has balance -2 and its right child 4 has
  # balance 0: a single left rotation is right; a double rotation is not.
  t <- AvlTree$new()
  for (x in c(2, 1, 4, 3, 5)) t$insert(x)
  t$remove(1)
  expect_equal(t$preorder(), c(4, 2, 3, 5))
  expect_true(t$validate())
})

test_that("avl_height_updated_after_rotation_bottom_up", {
  # Bug: after a rotation the new root's height is updated before the old
  # root (now its child), so it is computed from a stale height.
  t <- AvlTree$new()
  for (x in 1:3) t$insert(x)              # RR rotation at 1
  expect_equal(t$height(), 2)
  for (x in 4:7) t$insert(x)
  expect_equal(t$height(), 3)
  expect_true(t$validate())               # checks every stored height
})

test_that("rb_delete_fixup_handles_nil_x_with_parent", {
  # Deleting a black leaf: its replacement x is the sentinel, and the fix-up
  # must reach x's sibling through x$parent (set by the transplant).
  t <- RedBlackTree$new()
  for (x in c(10, 5, 15, 1)) t$insert(x)  # 10B (5B (1R), 15B)
  t$remove(1)                             # red leaf: no fix-up
  t$remove(15)                            # black leaf with nil x on the right
  expect_true(t$validate())
  expect_equal(t$preorder_colors(), list(list(10, "B"), list(5, "R")))
  expect_equal(t$black_height(), 1)
})

test_that("rb_root_is_recoloured_black_after_insert_fixup", {
  # Case 1 recolours the grandparent red; when that is the root, the final
  # `root$color <- "B"` must restore property 1.
  t <- RedBlackTree$new()
  for (x in c(10, 5, 15, 1)) t$insert(x)
  expect_equal(t$preorder_colors()[[1]], list(10, "B"))
  expect_true(t$validate())
})
