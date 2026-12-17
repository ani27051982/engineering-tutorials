# Unit tests: datastructures/balancedtree (AvlTree)
#
# Author: Animesh Kumar Dubey

ds_avl_height_bound <- function(n) 1.4405 * log2(n + 2) - 0.3277

test_that("an empty AVL tree", {
  t <- AvlTree$new()
  expect_equal(t$size(), 0)
  expect_equal(t$height(), 0)
  expect_equal(t$inorder(), numeric(0))
  expect_equal(t$preorder(), numeric(0))
  expect_true(t$validate())
  expect_false(t$contains(1))
  expect_false(t$remove(1))
  expect_error(t$min(), class = "tutorial_empty_error")
  expect_error(t$max(), class = "tutorial_empty_error")
})

test_that("the four insert rotations give the textbook shapes", {
  shape <- function(xs) { t <- AvlTree$new(); for (x in xs) t$insert(x); t$preorder() }
  expect_equal(shape(c(3, 2, 1)), c(2, 1, 3))   # LL -> rotate right
  expect_equal(shape(c(1, 2, 3)), c(2, 1, 3))   # RR -> rotate left
  expect_equal(shape(c(3, 1, 2)), c(2, 1, 3))   # LR -> left then right
  expect_equal(shape(c(1, 3, 2)), c(2, 1, 3))   # RL -> right then left
})

test_that("duplicates are rejected and keys must be numbers", {
  t <- AvlTree$new()
  expect_true(t$insert(5))
  expect_false(t$insert(5))
  expect_equal(t$size(), 1)
  expect_error(t$insert("a"), class = "tutorial_value_error")
  expect_error(t$insert(NA), class = "tutorial_value_error")
})

test_that("sorted inserts stay logarithmic, unlike the plain BST", {
  t <- AvlTree$new()
  for (x in 1:1000) t$insert(x)
  expect_true(t$validate())
  expect_lt(t$height(), ds_avl_height_bound(1000))
  expect_equal(t$min(), 1)
  expect_equal(t$max(), 1000)
  expect_equal(t$inorder(), as.numeric(1:1000))
})

test_that("removal with two children uses the in-order successor", {
  t <- AvlTree$new()
  for (x in c(4, 2, 6, 1, 3, 5, 7)) t$insert(x)
  expect_true(t$remove(4))
  expect_equal(t$preorder(), c(5, 2, 1, 3, 6, 7))
  expect_true(t$validate())
})

test_that("seeded random inserts and removes keep every invariant", {
  set.seed(21)
  t <- AvlTree$new()
  present <- numeric(0)
  for (step in 1:600) {
    x <- sample(0:200, 1)
    if (runif(1) < 0.6) {
      expect_equal(t$insert(x), !(x %in% present))
      present <- union(present, x)
    } else {
      expect_equal(t$remove(x), x %in% present)
      present <- setdiff(present, x)
    }
    if (step %% 50 == 0) {
      expect_true(t$validate())
      expect_equal(t$inorder(), sort(present))
      expect_equal(t$size(), length(present))
      if (length(present) > 0) expect_lt(t$height(), ds_avl_height_bound(length(present)))
    }
  }
})
