# Regression: named bugs in the two-pointer lessons added with threesum.
#
# Author: Animesh Kumar Dubey

test_that("three_sum reports each value triplet once despite many duplicates", {
  # Bug: not skipping equal first values / equal lo values after a hit.
  expect_identical(three_sum(c(-2, 0, 0, 2, 2, -2, 1, -1, 1, -1), 0),
                   list(c(-2, 0, 2), c(-2, 1, 1), c(-1, -1, 2), c(-1, 0, 1)))
})

test_that("three_sum honours the target instead of hard-coding 0", {
  expect_identical(three_sum(c(1, 2, 3, 4, 5, 6), 10), list(c(1, 3, 6), c(1, 4, 5), c(2, 3, 5)))
})
