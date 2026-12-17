# Unit tests: algorithms/graphtraversal/connectedcomponents (connected_components)
#
# Author: Animesh Kumar Dubey

test_that("connected_components groups and normalises", {
  expect_equal(connected_components(5, list(c(4, 3), c(1, 0))), list(c(0, 1), 2, c(3, 4)))
  expect_equal(connected_components(4, list(c(3, 0), c(2, 3))), list(c(0, 2, 3), 1))
})

test_that("connected_components treats edges as undirected and keeps singletons", {
  expect_equal(connected_components(3, list(c(2, 0))), list(c(0, 2), 1))
  expect_equal(connected_components(3, list()), list(0, 1, 2))
  expect_equal(connected_components(2, list(c(1, 1))), list(0, 1))  # self-loop
})

test_that("connected_components of the empty graph is an empty list", {
  expect_identical(connected_components(0, list()), list())
})

test_that("connected_components validates the graph", {
  expect_error(connected_components(3, list(c(0, 3))), class = "tutorial_index_error")
})
