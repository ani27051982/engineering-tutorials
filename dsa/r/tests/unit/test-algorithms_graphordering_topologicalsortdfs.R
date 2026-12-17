# Unit tests: algorithms/graphordering/topologicalsortdfs (topological_sort_dfs)
#
# Author: Animesh Kumar Dubey

test_that("topological_sort_dfs is the reverse finishing order", {
  expect_equal(topological_sort_dfs(6, list(c(5, 2), c(5, 0), c(4, 0), c(4, 1), c(2, 3), c(3, 1))), c(5, 4, 2, 3, 1, 0))
  expect_equal(topological_sort_dfs(4, list(c(0, 1), c(1, 2), c(2, 3))), 0:3)
  expect_equal(topological_sort_dfs(3, list()), c(2, 1, 0))
})

test_that("topological_sort_dfs returns integer(0) on any cycle", {
  expect_identical(topological_sort_dfs(3, list(c(0, 1), c(1, 2), c(2, 0))), integer(0))
  expect_identical(topological_sort_dfs(2, list(c(1, 1))), integer(0))
  expect_identical(topological_sort_dfs(4, list(c(0, 1), c(2, 3), c(3, 2))), integer(0))
  expect_identical(topological_sort_dfs(0, list()), integer(0))
})

test_that("topological_sort_dfs accepts a diamond (edge to a finished vertex)", {
  order <- topological_sort_dfs(4, list(c(0, 1), c(0, 2), c(1, 3), c(2, 3)))
  expect_equal(order, c(0, 2, 1, 3))
})

test_that("topological_sort_dfs handles a 5,000-vertex chain without deep recursion", {
  n <- 5000
  chain <- lapply(0:(n - 2), function(u) c(u, u + 1))
  expect_equal(topological_sort_dfs(n, chain), 0:(n - 1))
})

test_that("topological_sort_dfs validates the graph", {
  expect_error(topological_sort_dfs(2, list(c(0, 2))), class = "tutorial_index_error")
})
