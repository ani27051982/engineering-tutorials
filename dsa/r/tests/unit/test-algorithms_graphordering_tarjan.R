# Unit tests: algorithms/graphordering/tarjan (tarjan)
#
# Author: Animesh Kumar Dubey

test_that("tarjan finds the classic components, normalised", {
  edges <- list(c(0, 1), c(1, 2), c(2, 0), c(2, 3), c(3, 4), c(4, 5), c(5, 3), c(6, 5), c(6, 7), c(7, 6))
  expect_equal(tarjan(8, edges), list(c(0, 1, 2), c(3, 4, 5), c(6, 7)))
})

test_that("tarjan ignores edges into components that are already complete", {
  # 0 <-> 1 is found first; the later edge 2 -> 0 must not glue 2 and 3 to it.
  expect_equal(tarjan(4, list(c(0, 1), c(1, 0), c(2, 3), c(3, 2), c(2, 0))), list(c(0, 1), c(2, 3)))
  expect_equal(tarjan(4, list(c(3, 2), c(2, 3), c(3, 1), c(1, 0), c(0, 1))), list(c(0, 1), c(2, 3)))
})

test_that("tarjan: a DAG gives singletons, a self-loop merges nothing", {
  expect_equal(tarjan(3, list(c(2, 1), c(1, 0))), list(0, 1, 2))
  expect_equal(tarjan(1, list(c(0, 0))), list(0))
  expect_identical(tarjan(0, list()), list())
})

test_that("tarjan handles a 5,000-vertex ring without deep recursion", {
  n <- 5000
  ring <- lapply(0:(n - 1), function(u) c(u, (u + 1) %% n))
  expect_equal(tarjan(n, ring), list(0:(n - 1)))
})

test_that("tarjan validates the graph", {
  expect_error(tarjan(2, list(c(0, 2))), class = "tutorial_index_error")
})
