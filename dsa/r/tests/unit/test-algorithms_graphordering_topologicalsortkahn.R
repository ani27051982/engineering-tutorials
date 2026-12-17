# Unit tests: algorithms/graphordering/topologicalsortkahn (topological_sort_kahn)
#
# Author: Animesh Kumar Dubey

test_that("topological_sort_kahn seeds the queue in ascending id order", {
  expect_equal(topological_sort_kahn(4, list(c(2, 0), c(0, 1), c(3, 1))), c(2, 3, 0, 1))
  expect_equal(topological_sort_kahn(3, list()), c(0, 1, 2))
})

test_that("topological_sort_kahn returns an empty vector on a cycle", {
  # 2 -> 0 -> 1 -> 2 is a cycle; 3 alone would be fine.
  expect_equal(topological_sort_kahn(4, list(c(2, 0), c(0, 1), c(3, 1), c(1, 2))), integer(0))
})

test_that("topological_sort_kahn rejects invalid vertices and sizes", {
  expect_error(topological_sort_kahn(2, list(c(0, 2))), class = "tutorial_index_error")
  expect_error(topological_sort_kahn(-1, list()), class = "tutorial_value_error")
})
