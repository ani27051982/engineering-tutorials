# Unit tests: algorithms/graphordering/kosaraju (kosaraju)
#
# Author: Animesh Kumar Dubey

test_that("kosaraju finds the classic components, normalised", {
  edges <- list(c(0, 1), c(1, 2), c(2, 0), c(2, 3), c(3, 4), c(4, 5), c(5, 3), c(6, 5), c(6, 7), c(7, 6))
  expect_equal(kosaraju(8, edges), list(c(0, 1, 2), c(3, 4, 5), c(6, 7)))
})

test_that("kosaraju: a DAG gives singletons, a self-loop merges nothing", {
  expect_equal(kosaraju(3, list(c(0, 1), c(1, 2))), list(0, 1, 2))
  expect_equal(kosaraju(2, list(c(0, 0), c(0, 1))), list(0, 1))
  expect_identical(kosaraju(0, list()), list())
})

test_that("kosaraju: one-way links between cycles do not merge them", {
  expect_equal(kosaraju(4, list(c(2, 3), c(3, 2), c(3, 0), c(0, 1), c(1, 0))), list(c(0, 1), c(2, 3)))
})

test_that("kosaraju handles a 5,000-vertex ring without deep recursion", {
  n <- 5000
  ring <- lapply(0:(n - 1), function(u) c(u, (u + 1) %% n))
  expect_equal(kosaraju(n, ring), list(0:(n - 1)))
})

test_that("kosaraju validates the graph", {
  expect_error(kosaraju(2, list(c(0, 2))), class = "tutorial_index_error")
})
