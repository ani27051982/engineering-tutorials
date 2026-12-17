# Unit tests: algorithms/dynamicprogramming/longestincreasingsubsequence (lis_length, lis_sequence)
#
# Author: Animesh Kumar Dubey

test_that("lis_length handles empty, single and strictly increasing input", {
  expect_identical(lis_length(numeric(0)), 0)
  expect_identical(lis_length(list()), 0)
  expect_identical(lis_length(5), 1)
  expect_identical(lis_length(1:6), 6)
})

test_that("lis_length is strict: equal values do not extend a subsequence", {
  expect_identical(lis_length(c(7, 7, 7, 7)), 1)
  expect_identical(lis_length(c(1, 3, 3, 2, 2, 4, 4, 5)), 4)
})

test_that("lis_sequence returns the canonical (earliest positions) answer", {
  expect_identical(lis_sequence(c(10, 9, 2, 5, 3, 7, 101, 18)), c(2, 5, 7, 101))
  expect_identical(lis_sequence(c(3, 10, 2, 1, 20)), c(3, 10, 20))
  expect_identical(lis_sequence(numeric(0)), numeric(0))
  expect_identical(lis_sequence(c(5, 4, 3)), 5)
})

test_that("lis_sequence is strictly increasing and as long as lis_length", {
  set.seed(11)
  for (trial in 1:30) {
    xs <- sample(-5:5, sample(0:15, 1), replace = TRUE)
    s <- lis_sequence(xs)
    expect_length(s, lis_length(xs))
    if (length(s) > 1) expect_true(all(diff(s) > 0))
  }
})

test_that("lis functions accept a list, leave the input alone and reject NA", {
  xs <- c(2, 1, 3)
  expect_identical(lis_sequence(list(2L, 1L, 3L)), c(2, 3))
  lis_length(xs)
  expect_identical(xs, c(2, 1, 3))
  expect_error(lis_length(c(1, NA)), class = "tutorial_value_error")
  expect_error(lis_sequence("abc"), class = "tutorial_value_error")
})
