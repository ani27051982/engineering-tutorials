# Unit tests: algorithms/searching/interpolationsearch (interpolation_search)
#
# Author: Animesh Kumar Dubey

test_that("interpolation_search finds values in uniform data", {
  xs <- seq(10, 100, by = 10)
  for (k in seq_along(xs)) expect_equal(interpolation_search(xs, xs[k]), k - 1)
  expect_equal(interpolation_search(xs, 55), -1)
  expect_equal(interpolation_search(xs, 5), -1)
  expect_equal(interpolation_search(xs, 105), -1)
})

test_that("interpolation_search does not divide by zero on an all-equal range", {
  expect_equal(interpolation_search(rep(7, 5), 7), 0)
  expect_equal(interpolation_search(rep(7, 5), 8), -1)
  expect_equal(interpolation_search(rep(7, 5), 6), -1)
})

test_that("interpolation_search returns the leftmost duplicate", {
  expect_equal(interpolation_search(c(1, 2, 2, 2, 2, 2, 9), 2), 1)
})

test_that("interpolation_search works on skewed data and empty input", {
  xs <- 2^(0:20)
  expect_equal(interpolation_search(xs, 1024), 10)
  expect_equal(interpolation_search(xs, 3), -1)
  expect_equal(interpolation_search(numeric(0), 3), -1)
})

test_that("interpolation_search rejects a bad target", {
  expect_error(interpolation_search(c(1, 2), "a"), class = "tutorial_value_error")
})
