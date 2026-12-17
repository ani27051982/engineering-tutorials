# Unit tests: algorithms/graphutil (graphutil_adjacency, graphutil_neighbors, GraphMinHeap)
#
# Author: Animesh Kumar Dubey

test_that("GraphMinHeap pops keys in ascending order", {
  h <- GraphMinHeap$new()
  for (k in c(5, 1, 4, 1, 3)) h$push(k, paste0("v", k))
  expect_equal(h$size(), 5)
  expect_equal(h$peek()$key, 1)
  keys <- c()
  while (!h$is_empty()) keys <- c(keys, h$pop()$key)
  expect_equal(keys, c(1, 1, 3, 4, 5))
  expect_error(h$pop(), class = "tutorial_empty_error")
})

test_that("undirected edges appear in both adjacency lists in insertion order", {
  adj <- graphutil_adjacency(3, list(c(0, 2), c(0, 1)), directed = FALSE)
  expect_equal(graphutil_neighbors(adj, 0), c(2, 1))
  expect_equal(graphutil_neighbors(adj, 1), 0)
  expect_equal(graphutil_neighbors(adj, 2), 0)
})

test_that("directed edges appear only in the source list", {
  adj <- graphutil_adjacency(2, list(c(0, 1)), directed = TRUE)
  expect_equal(graphutil_neighbors(adj, 0), 1)
  expect_equal(graphutil_neighbors(adj, 1), integer(0))
})

test_that("weights default to 1 and fixture-style edge lists are accepted", {
  adj <- graphutil_adjacency(3, list(list(0L, 1L, 7L), list(1L, 2L)), directed = TRUE)
  expect_equal(adj$weights[[1]], 7)
  expect_equal(adj$weights[[2]], 1)
  expect_equal(graphutil_adjacency(2, list(), directed = FALSE)$targets, list(integer(0), integer(0)))
  expect_equal(graphutil_adjacency(0, NULL, directed = TRUE)$n, 0L)
})

test_that("invalid vertices, sizes, edges and flags are rejected", {
  expect_error(graphutil_adjacency(2, list(c(0, 2)), FALSE), class = "tutorial_index_error")
  expect_error(graphutil_adjacency(-1, list(), FALSE), class = "tutorial_value_error")
  expect_error(graphutil_adjacency(2, list(c(0)), FALSE), class = "tutorial_value_error")
  expect_error(graphutil_adjacency(2, list(c(0, 1, NA)), FALSE), class = "tutorial_value_error")
  expect_error(graphutil_adjacency(2, list(), NA), class = "tutorial_value_error")
  expect_error(graphutil_neighbors(graphutil_adjacency(2, list(), FALSE), 2), class = "tutorial_index_error")
})
