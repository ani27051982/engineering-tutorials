# Unit tests: datastructures/binarytree (BinaryTree)
#
# Author: Animesh Kumar Dubey

test_that("the empty tree has no nodes and no LCA", {
  for (input in list(list(), list(NULL), c(NA, NA))) {
    t <- BinaryTree$new(input)
    expect_equal(t$size(), 0)
    expect_equal(t$height(), 0)
    expect_equal(t$preorder(), numeric(0))
    expect_equal(t$postorder_iterative(), numeric(0))
    expect_equal(t$level_order(), list())
    expect_equal(t$to_level_order(), list())
    expect_error(t$lca(1, 1), class = "tutorial_value_error")
  }
  expect_equal(BinaryTree$new()$size(), 0)
})

test_that("construction follows the level-order rule; NULL nodes take no children", {
  t <- BinaryTree$new(list(1, NULL, 2, 3))      # 3 goes under 2, not under the missing left child
  expect_equal(t$preorder(), c(1, 2, 3))
  expect_equal(t$inorder(), c(1, 3, 2))
  expect_equal(t$level_order(), list(1, 2, 3))
  expect_equal(BinaryTree$new(c(1, NA, 2, 3))$to_level_order(), list(1, NULL, 2, 3))
})

test_that("values left without a parent make the list invalid", {
  expect_error(BinaryTree$new(list(NULL, 1)), class = "tutorial_value_error")
  expect_error(BinaryTree$new(list(1, NULL, NULL, 5)), class = "tutorial_value_error")
  expect_error(BinaryTree$new(list(1, "a")), class = "tutorial_value_error")
  expect_equal(BinaryTree$new(list(1, NULL, NULL, NULL))$size(), 1)   # trailing NULLs are fine
})

test_that("all six depth-first traversals agree on a full tree", {
  t <- BinaryTree$new(1:7)
  expect_equal(t$preorder(), c(1, 2, 4, 5, 3, 6, 7))
  expect_equal(t$inorder(), c(4, 2, 5, 1, 6, 3, 7))
  expect_equal(t$postorder(), c(4, 5, 2, 6, 7, 3, 1))
  expect_equal(t$preorder_iterative(), t$preorder())
  expect_equal(t$inorder_iterative(), t$inorder())
  expect_equal(t$postorder_iterative(), t$postorder())
  expect_equal(t$level_order(), list(1, c(2, 3), c(4, 5, 6, 7)))
  expect_equal(t$size(), 7)
  expect_equal(t$height(), 3)
})

test_that("iterative traversals equal the recursive ones on seeded random trees", {
  set.seed(3)
  for (trial in 1:25) {
    n <- sample(1:30, 1)
    entries <- as.list(sample(100, n))
    entries[sample(n, n %/% 3)] <- list(NULL)
    entries[[1]] <- 0
    # Drop values that would be left without a parent, then build.
    t <- tryCatch(BinaryTree$new(entries), tutorial_value_error = function(e) NULL)
    if (is.null(t)) next
    expect_equal(t$preorder_iterative(), t$preorder())
    expect_equal(t$inorder_iterative(), t$inorder())
    expect_equal(t$postorder_iterative(), t$postorder())
    expect_equal(t$size(), length(t$preorder()))
    expect_equal(BinaryTree$new(t$to_level_order())$to_level_order(), t$to_level_order())
  }
})

test_that("mirror swaps every pair of children in place", {
  t <- BinaryTree$new(list(1, 2, 3, NULL, 4))
  t$mirror()
  expect_equal(t$to_level_order(), list(1, 3, 2, NULL, NULL, 4))
  expect_equal(t$inorder(), rev(BinaryTree$new(list(1, 2, 3, NULL, 4))$inorder()))
  t$mirror()
  expect_equal(t$to_level_order(), list(1, 2, 3, NULL, 4))
})

test_that("lca handles ancestors of themselves and of each other", {
  t <- BinaryTree$new(list(3, 5, 1, 6, 2, 0, 8, NULL, NULL, 7, 4))
  expect_equal(t$lca(5, 1), 3)
  expect_equal(t$lca(5, 4), 5)            # a node is its own ancestor
  expect_equal(t$lca(7, 4), 2)
  expect_equal(t$lca(6, 6), 6)
  expect_equal(t$lca(7, 8), 3)
  expect_error(t$lca(5, 99), class = "tutorial_value_error")
  expect_error(t$lca(99, 5), class = "tutorial_value_error")
})

test_that("a deep chain works for the iterative methods", {
  # Right chain of 2,000 nodes: level-order list 1, NULL, 2, NULL, 3, ...
  n <- 2000
  entries <- vector("list", 2 * n - 1)
  entries[seq(1, 2 * n - 1, by = 2)] <- as.list(as.numeric(1:n))
  t <- BinaryTree$new(entries)
  expect_equal(t$height(), n)
  expect_equal(t$preorder_iterative(), as.numeric(1:n))
  expect_equal(t$inorder_iterative(), as.numeric(1:n))
  expect_equal(t$postorder_iterative(), as.numeric(n:1))
  expect_equal(t$lca(n, 1), 1)
})
