# Unit tests: algorithms/minimumspanningtree/kruskal (kruskal, core_union_find)
#
# Author: Animesh Kumar Dubey

test_that("kruskal returns accepted edges in acceptance order, as given", {
  edges <- list(c(0, 1, 2), c(0, 3, 6), c(1, 2, 3), c(1, 3, 8), c(1, 4, 5), c(2, 4, 7), c(3, 4, 9))
  expect_equal(kruskal(5, edges), list(c(0, 1, 2), c(1, 2, 3), c(1, 4, 5), c(0, 3, 6)))
  expect_equal(kruskal(2, list(c(1, 0, 7))), list(c(1, 0, 7)))  # orientation kept
})

test_that("kruskal breaks weight ties by input order (stable sort)", {
  edges <- list(c(2, 3, 1), c(0, 1, 1), c(1, 2, 2), c(0, 2, 2), c(0, 3, 5))
  expect_equal(kruskal(4, edges), list(c(2, 3, 1), c(0, 1, 1), c(1, 2, 2)))
})

test_that("kruskal fills in a missing weight, skips self-loops and builds forests", {
  expect_equal(kruskal(3, list(c(0, 1), c(1, 2, 5))), list(c(0, 1, 1), c(1, 2, 5)))
  expect_equal(kruskal(3, list(c(0, 0, -5), c(0, 1, 2), c(1, 2, 2))), list(c(0, 1, 2), c(1, 2, 2)))
  expect_equal(kruskal(5, list(c(0, 1, 3), c(3, 4, 1))), list(c(3, 4, 1), c(0, 1, 3)))
  expect_identical(kruskal(0, list()), list())
  expect_identical(kruskal(1, list()), list())
})

test_that("core_union_find unions by rank with path compression", {
  sets <- core_union_find(5)
  expect_true(sets$union(0, 1))
  expect_true(sets$union(2, 3))
  expect_false(sets$union(1, 0))
  expect_true(sets$union(1, 3))
  expect_equal(length(unique(vapply(0:3, sets$find, numeric(1)))), 1)
  expect_false(sets$find(4) == sets$find(0))
})

test_that("kruskal validates the graph", {
  expect_error(kruskal(2, list(c(0, 2, 1))), class = "tutorial_index_error")
})
