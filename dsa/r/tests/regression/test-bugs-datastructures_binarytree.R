# Regression: named bugs in the binary tree (contract section 6).
#
# Author: Animesh Kumar Dubey

test_that("binary_tree_null_nodes_do_not_take_children", {
  # Bug: giving NULL entries children too (array-heap indexing 2i+1, 2i+2)
  # puts 3 under the missing left child instead of under 2.
  t <- BinaryTree$new(list(1, NULL, 2, 3))
  expect_equal(t$level_order(), list(1, 2, 3))
  expect_equal(t$lca(2, 3), 2)
  expect_equal(t$to_level_order(), list(1, NULL, 2, 3))
})

test_that("postorder_iterative_visits_right_subtree_before_parent", {
  # Bug: emitting a node as soon as its left side is done.
  t <- BinaryTree$new(list(1, 2, 3, NULL, 4, 5))
  expect_equal(t$postorder_iterative(), c(4, 2, 5, 3, 1))
  expect_equal(t$postorder_iterative(), t$postorder())
})

test_that("lca_missing_value_is_error_not_the_other_node", {
  # Bug: the common recursive LCA returns the node it did find (5) when the
  # other value (99) is not in the tree.
  t <- BinaryTree$new(list(3, 5, 1, 6, 2))
  expect_error(t$lca(5, 99), class = "tutorial_value_error")
  expect_error(t$lca(99, 99), class = "tutorial_value_error")
})
