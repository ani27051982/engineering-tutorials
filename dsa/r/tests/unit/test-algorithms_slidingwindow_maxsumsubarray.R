# Unit tests: algorithms/slidingwindow/maxsumsubarray (max_sum_subarray)
#
# Author: Animesh Kumar Dubey

test_that("max_sum_subarray finds the best window of size k", {
  expect_identical(max_sum_subarray(c(2, 1, 5, 1, 3, 2), 3), 9)
  expect_identical(max_sum_subarray(c(1, 4, 2, 10, 23, 3, 1, 0, 20), 4), 39)
})

test_that("max_sum_subarray handles k = 1, k = n and the last window", {
  expect_identical(max_sum_subarray(c(4, -1, 9, 2), 1), 9)
  expect_identical(max_sum_subarray(c(1, 2, 3), 3), 6)
  expect_identical(max_sum_subarray(c(1, 1, 1, 9), 2), 10)   # best window is the last one
})

test_that("max_sum_subarray works when every number is negative", {
  expect_identical(max_sum_subarray(c(-8, -3, -6, -2, -5, -4), 2), -7)
})

test_that("max_sum_subarray rejects k outside 1..n", {
  expect_error(max_sum_subarray(c(1, 2), 0), class = "tutorial_value_error")
  expect_error(max_sum_subarray(c(1, 2), 3), class = "tutorial_value_error")
  expect_error(max_sum_subarray(numeric(0), 1), class = "tutorial_value_error")
  expect_error(max_sum_subarray(c(1, 2), 1.5), class = "tutorial_value_error")
  expect_error(max_sum_subarray(c(1, NA), 1), class = "tutorial_value_error")
})
