# Unit tests: algorithms/shortestpath/bellmanford (bellman_ford)
#
# Author: Animesh Kumar Dubey

test_that("bellman_ford handles negative edges without a negative cycle", {
  edges <- list(c(0, 1, 4), c(0, 2, 5), c(1, 2, -3), c(2, 3, 2))
  expect_equal(bellman_ford(4, edges, directed = TRUE, source = 0), c(0, 4, 1, 3))
})

test_that("bellman_ford marks unreachable vertices NA, and -1 is a real distance", {
  expect_equal(bellman_ford(3, list(c(0, 1, -1)), directed = TRUE, source = 0), c(0, -1, NA))
})

test_that("bellman_ford needs several rounds when edges are listed backwards", {
  edges <- list(c(3, 4, 1), c(2, 3, 1), c(1, 2, 1), c(0, 1, 1))
  expect_equal(bellman_ford(5, edges, directed = TRUE, source = 0), c(0, 1, 2, 3, 4))
})

test_that("bellman_ford reports reachable negative cycles only", {
  expect_error(bellman_ford(3, list(c(0, 1, 1), c(1, 2, -2), c(2, 1, 1)), TRUE, 0), class = "tutorial_value_error")
  expect_error(bellman_ford(2, list(c(0, 1, -1)), directed = FALSE, source = 0), class = "tutorial_value_error")
  # The cycle 1 <-> 2 is negative but the source 0 cannot reach it.
  expect_equal(bellman_ford(3, list(c(1, 2, -2), c(2, 1, 1)), directed = TRUE, source = 0), c(0, NA, NA))
})

test_that("bellman_ford defaults missing weights to 1 and handles a single vertex", {
  expect_equal(bellman_ford(3, list(c(0, 1), c(1, 2)), directed = TRUE, source = 0), c(0, 1, 2))
  expect_equal(bellman_ford(1, list(), directed = TRUE, source = 0), 0)
})

test_that("bellman_ford validates the graph and source", {
  expect_error(bellman_ford(2, list(), TRUE, 5), class = "tutorial_index_error")
  expect_error(bellman_ford(2, list(c(0, 3, 1)), TRUE, 0), class = "tutorial_index_error")
})
