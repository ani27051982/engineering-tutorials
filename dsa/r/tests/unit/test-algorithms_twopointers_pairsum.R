# Unit tests: algorithms/twopointers/pairsum (pair_sum)
#
# Author: Animesh Kumar Dubey

test_that("pair_sum returns 0-based indices or an empty vector", {
  expect_equal(pair_sum(c(1, 2, 4, 7, 11, 15), 15), c(2, 4))
  expect_equal(pair_sum(c(1, 2, 3), 7), integer(0))
  expect_equal(pair_sum(numeric(0), 0), integer(0))
  expect_equal(pair_sum(c(5), 10), integer(0))  # one element cannot pair with itself
})
