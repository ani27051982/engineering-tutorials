# Unit tests: algorithms/shortestpath/floydwarshall (floyd_warshall)
#
# Author: Animesh Kumar Dubey

test_that("floyd_warshall computes all pairs, NA when unreachable", {
  d <- floyd_warshall(4, list(c(0, 1, 5), c(0, 3, 10), c(1, 2, 3), c(2, 3, 1)), directed = TRUE)
  expect_equal(d, rbind(c(0, 5, 8, 9), c(NA, 0, 3, 4), c(NA, NA, 0, 1), c(NA, NA, NA, 0)))
})

test_that("floyd_warshall keeps the cheapest parallel edge and ignores positive self-loops", {
  d <- floyd_warshall(2, list(c(0, 1, 9), c(0, 1, 4), c(0, 0, 3)), directed = FALSE)
  expect_equal(d, rbind(c(0, 4), c(4, 0)))
})

test_that("floyd_warshall allows negative edges but rejects any negative cycle", {
  d <- floyd_warshall(3, list(c(0, 1, 2), c(1, 2, -1)), directed = TRUE)
  expect_equal(d[1, ], c(0, 2, 1))
  expect_error(floyd_warshall(2, list(c(1, 1, -1)), directed = TRUE), class = "tutorial_value_error")
  expect_error(floyd_warshall(3, list(c(1, 2, -2), c(2, 1, 1)), directed = TRUE), class = "tutorial_value_error")
  expect_error(floyd_warshall(2, list(c(0, 1, -1)), directed = FALSE), class = "tutorial_value_error")
})

test_that("floyd_warshall on empty and single-vertex graphs", {
  expect_equal(dim(floyd_warshall(0, list(), directed = TRUE)), c(0, 0))
  expect_equal(floyd_warshall(1, list(), directed = TRUE), matrix(0, 1, 1))
})

test_that("floyd_warshall validates the graph", {
  expect_error(floyd_warshall(2, list(c(0, 2, 1)), directed = TRUE), class = "tutorial_index_error")
})
