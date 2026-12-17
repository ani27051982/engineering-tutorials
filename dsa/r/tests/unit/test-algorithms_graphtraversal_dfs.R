# Unit tests: algorithms/graphtraversal/dfs (dfs)
#
# Author: Animesh Kumar Dubey

test_that("dfs visits in recursive pre-order, neighbours in insertion order", {
  edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))
  expect_equal(dfs(6, edges, directed = FALSE, source = 0), c(0, 1, 3, 4, 2, 5))
})

test_that("dfs only reaches the source's component", {
  expect_equal(sort(dfs(4, list(c(0, 1)), directed = FALSE, source = 1)), c(0, 1))
  expect_equal(dfs(3, list(c(0, 1), c(1, 2)), directed = TRUE, source = 2), 2)
})

test_that("dfs rejects an invalid source", {
  expect_error(dfs(2, list(), directed = FALSE, source = 5), class = "tutorial_index_error")
})
