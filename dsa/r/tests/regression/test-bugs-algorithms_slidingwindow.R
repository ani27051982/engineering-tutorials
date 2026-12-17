# Regression: named bugs in the sliding-window lessons.
#
# Author: Animesh Kumar Dubey

test_that("max_sum_subarray does not start the best sum at 0", {
  expect_identical(max_sum_subarray(c(-8, -3, -6, -2, -5, -4), 2), -7)
})

test_that("max_sum_subarray reaches the last window", {
  expect_identical(max_sum_subarray(c(1, 1, 1, 9), 2), 10)
})

test_that("longest_substring_without_repeats never moves start backwards", {
  expect_identical(longest_substring_without_repeats("abba"), "ab")
})

test_that("longest_substring_without_repeats keeps the leftmost window on ties", {
  expect_identical(longest_substring_without_repeats("pwwkew"), "wke")
  expect_identical(longest_substring_without_repeats("aab"), "ab")
})

test_that("minimum_window_substring respects multiplicity", {
  expect_identical(minimum_window_substring("a", "aa"), "")
})

test_that("minimum_window_substring does not fold case", {
  expect_identical(minimum_window_substring("aAbB", "ab"), "aAb")
})
