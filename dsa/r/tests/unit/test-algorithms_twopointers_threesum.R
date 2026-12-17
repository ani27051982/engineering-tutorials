# Unit tests: algorithms/twopointers/threesum (three_sum)
#
# Author: Animesh Kumar Dubey

test_that("three_sum returns distinct sorted triplets in lexicographic order", {
  expect_identical(three_sum(c(-1, 0, 1, 2, -1, -4), 0), list(c(-1, -1, 2), c(-1, 0, 1)))
  expect_identical(three_sum(c(0, 0, 0, 0), 0), list(c(0, 0, 0)))
})

test_that("three_sum works for any target, not only zero", {
  expect_identical(three_sum(1:6, 10), list(c(1, 3, 6), c(1, 4, 5), c(2, 3, 5)))
  expect_identical(three_sum(c(-5, -3, -1, 0, 2, 4), -4),
                   list(c(-5, -3, 4), c(-5, -1, 2), c(-3, -1, 0)))
})

test_that("three_sum returns list() for short input or no answer", {
  expect_identical(three_sum(numeric(0), 0), list())
  expect_identical(three_sum(c(0, 0), 0), list())
  expect_identical(three_sum(c(1, 2, 4), 0), list())
})

test_that("three_sum leaves its input unsorted and rejects bad input", {
  xs <- c(3, -1, -2)
  expect_identical(three_sum(xs, 0), list(c(-2, -1, 3)))
  expect_identical(xs, c(3, -1, -2))
  expect_error(three_sum(c(1, NA, 2), 0), class = "tutorial_value_error")
  expect_error(three_sum(c(1, 2, 3), NA), class = "tutorial_value_error")
})
