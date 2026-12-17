# Unit tests: algorithms/graphtraversal/cycledetection (has_cycle)
#
# Author: Animesh Kumar Dubey

test_that("has_cycle on directed graphs uses grey, not just visited", {
  expect_false(has_cycle(4, list(c(0, 1), c(0, 2), c(1, 3), c(2, 3)), directed = TRUE))  # diamond
  expect_true(has_cycle(3, list(c(0, 1), c(1, 2), c(2, 0)), directed = TRUE))
  expect_true(has_cycle(2, list(c(1, 1)), directed = TRUE))                              # self-loop
  expect_false(has_cycle(3, list(c(0, 1), c(1, 2)), directed = TRUE))
  expect_true(has_cycle(2, list(c(0, 1), c(1, 0)), directed = TRUE))
})

test_that("has_cycle finds cycles not reachable from vertex 0", {
  expect_true(has_cycle(4, list(c(0, 1), c(2, 3), c(3, 2)), directed = TRUE))
  expect_true(has_cycle(5, list(c(0, 1), c(2, 3), c(3, 4), c(4, 2)), directed = FALSE))
})

test_that("has_cycle on undirected multigraphs skips only the arrival edge", {
  expect_false(has_cycle(2, list(c(0, 1)), directed = FALSE))
  expect_true(has_cycle(2, list(c(0, 1), c(1, 0)), directed = FALSE))  # parallel edges
  expect_true(has_cycle(1, list(c(0, 0)), directed = FALSE))           # self-loop
  expect_false(has_cycle(5, list(c(0, 1), c(0, 2), c(1, 3), c(1, 4)), directed = FALSE))
})

test_that("has_cycle on empty graphs and graphs without edges", {
  expect_false(has_cycle(0, list(), directed = TRUE))
  expect_false(has_cycle(3, list(), directed = FALSE))
})

test_that("has_cycle handles a 5,000-vertex path and ring without deep recursion", {
  n <- 5000
  path <- lapply(0:(n - 2), function(u) c(u, u + 1))
  expect_false(has_cycle(n, path, directed = TRUE))
  expect_true(has_cycle(n, c(path, list(c(n - 1, 0))), directed = TRUE))
  expect_true(has_cycle(n, c(path, list(c(n - 1, 0))), directed = FALSE))
})

test_that("has_cycle validates the graph", {
  expect_error(has_cycle(2, list(c(0, 5)), directed = TRUE), class = "tutorial_index_error")
  expect_error(has_cycle(-1, list(), directed = TRUE), class = "tutorial_value_error")
})
