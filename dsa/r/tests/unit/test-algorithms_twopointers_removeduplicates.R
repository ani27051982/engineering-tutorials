# Unit tests: algorithms/twopointers/removeduplicates (remove_duplicates)
#
# Author: Animesh Kumar Dubey

test_that("remove_duplicates keeps one copy of each value and leaves the input alone", {
  xs <- c(0, 0, 1, 1, 1, 2)
  expect_equal(remove_duplicates(xs), c(0, 1, 2))
  expect_equal(xs, c(0, 0, 1, 1, 1, 2))
  expect_equal(remove_duplicates(numeric(0)), numeric(0))
})
