# Unit tests: algorithms/graphtraversal/bfs (bfs)
#
# Author: Animesh Kumar Dubey

tree_edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))

test_that("bfs visits level by level in edge insertion order", {
  expect_equal(bfs(6, tree_edges, directed = FALSE, source = 0), c(0, 1, 2, 3, 4, 5))
  expect_equal(bfs(3, list(c(0, 2), c(0, 1)), directed = FALSE, source = 0), c(0, 2, 1))
})

test_that("bfs only reaches the source's component and respects direction", {
  expect_equal(bfs(4, list(c(0, 1)), directed = FALSE, source = 2), 2)
  expect_equal(bfs(3, list(c(0, 1), c(1, 2)), directed = TRUE, source = 1), c(1, 2))
})

test_that("bfs rejects an invalid source", {
  expect_error(bfs(2, list(c(0, 1)), directed = FALSE, source = -1), class = "tutorial_index_error")
  expect_error(bfs(2, list(c(0, 1)), directed = FALSE, source = 2), class = "tutorial_index_error")
})
