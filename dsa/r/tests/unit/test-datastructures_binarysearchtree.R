# Unit tests: datastructures/binarysearchtree (BinarySearchTree)
#
# Author: Animesh Kumar Dubey

build_tree <- function(values) {
  t <- BinarySearchTree$new()
  for (x in values) t$insert(x)
  t
}

test_that("an empty tree has size and height 0", {
  t <- BinarySearchTree$new()
  expect_equal(t$size(), 0)
  expect_equal(t$height(), 0)
  expect_equal(t$inorder(), numeric(0))
  expect_equal(t$preorder(), numeric(0))
  expect_error(t$min(), class = "tutorial_empty_error")
  expect_error(t$max(), class = "tutorial_empty_error")
})

test_that("insert rejects duplicates", {
  t <- BinarySearchTree$new()
  expect_true(t$insert(5))
  expect_false(t$insert(5))
  expect_equal(t$size(), 1)
})

test_that("traversals, min, max and height", {
  t <- build_tree(c(50, 30, 70, 20, 40, 60, 80))
  expect_equal(t$inorder(), c(20, 30, 40, 50, 60, 70, 80))
  expect_equal(t$preorder(), c(50, 30, 20, 40, 70, 60, 80))
  expect_equal(t$min(), 20)
  expect_equal(t$max(), 80)
  expect_equal(t$height(), 3)
})

test_that("contains follows the BST property", {
  t <- build_tree(c(8, 3, 10))
  expect_true(t$contains(3))
  expect_false(t$contains(4))
})

test_that("remove handles leaf, one child and two children", {
  t <- build_tree(c(50, 30, 70, 20, 40, 60, 80, 65))
  expect_true(t$remove(20))   # leaf
  expect_true(t$remove(60))   # one child (65)
  expect_equal(t$preorder(), c(50, 30, 40, 70, 65, 80))
  expect_true(t$remove(50))   # two children: successor 65 moves up
  expect_equal(t$preorder(), c(65, 30, 40, 70, 80))
  expect_false(t$remove(50))
  expect_equal(t$size(), 5)
})

test_that("removing the only node empties the tree", {
  t <- build_tree(1)
  expect_true(t$remove(1))
  expect_equal(t$size(), 0)
  expect_equal(t$height(), 0)
  expect_true(t$insert(2))
})

test_that("sorted inserts produce a chain whose height equals size", {
  t <- build_tree(1:6)
  expect_equal(t$height(), 6)
  expect_equal(t$preorder(), 1:6)
})

test_that("keys must be single numbers", {
  t <- BinarySearchTree$new()
  expect_error(t$insert("a"), class = "tutorial_value_error")
  expect_error(t$insert(NA_real_), class = "tutorial_value_error")
  expect_error(t$contains(c(1, 2)), class = "tutorial_value_error")
})
