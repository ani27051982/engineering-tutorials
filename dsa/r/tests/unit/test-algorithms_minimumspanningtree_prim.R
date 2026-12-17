# Unit tests: algorithms/minimumspanningtree/prim (prim)
#
# Author: Animesh Kumar Dubey

core_prim_total <- function(chosen) sum(vapply(chosen, function(e) e[[3]], numeric(1)))

test_that("prim finds a minimum spanning tree with u already in the tree", {
  edges <- list(c(0, 1, 2), c(0, 3, 6), c(1, 2, 3), c(1, 3, 8), c(1, 4, 5), c(2, 4, 7), c(3, 4, 9))
  chosen <- prim(5, edges)
  expect_equal(core_prim_total(chosen), 16)
  expect_length(chosen, 4)
  expect_equal(chosen[[1]], c(0, 1, 2))  # first edge leaves vertex 0
})

test_that("prim skips stale heap entries and keeps the cheapest parallel edge", {
  expect_equal(prim(2, list(c(0, 1, 9), c(1, 0, 4), c(0, 1, 6))), list(c(0, 1, 4)))
  chosen <- prim(6, list(c(0, 1, 10), c(1, 2, 10), c(2, 3, 1), c(3, 4, 1), c(4, 5, 1), c(0, 5, 2), c(1, 4, 3)))
  expect_equal(core_prim_total(chosen), 8)
  expect_length(chosen, 5)
})

test_that("prim restarts in every component and ignores self-loops", {
  chosen <- prim(5, list(c(0, 1, 3), c(3, 4, 1)))
  expect_equal(core_prim_total(chosen), 4)
  expect_length(chosen, 2)
  expect_equal(prim(2, list(c(0, 0, -5), c(0, 1, 2))), list(c(0, 1, 2)))
  expect_identical(prim(0, list()), list())
  expect_identical(prim(3, list()), list())
})

test_that("prim handles negative weights and default weights", {
  expect_equal(core_prim_total(prim(4, list(c(0, 1, -3), c(1, 2, -1), c(2, 3, 4), c(0, 3, 2), c(0, 2, 0)))), -2)
  expect_equal(prim(2, list(c(0, 1))), list(c(0, 1, 1)))
})

test_that("prim validates the graph", {
  expect_error(prim(2, list(c(0, 2, 1))), class = "tutorial_index_error")
})
