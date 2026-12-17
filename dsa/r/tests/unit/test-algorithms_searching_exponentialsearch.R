# Unit tests: algorithms/searching/exponentialsearch (exponential_search)
#
# Author: Animesh Kumar Dubey

test_that("exponential_search finds every element, including the first and last", {
  xs <- c(2, 3, 4, 10, 40, 41, 42)
  for (k in seq_along(xs)) expect_equal(exponential_search(xs, xs[k]), k - 1)
  expect_equal(exponential_search(xs, 5), -1)
  expect_equal(exponential_search(xs, 1), -1)
  expect_equal(exponential_search(xs, 50), -1)
})

test_that("exponential_search handles empty input and duplicates", {
  expect_equal(exponential_search(numeric(0), 1), -1)
  expect_equal(exponential_search(c(1, 5, 5, 5, 5, 5, 5, 5, 5), 5), 1)
})

test_that("exponential_search agrees with binary_search on seeded random data", {
  set.seed(8)
  for (trial in 1:30) {
    xs <- sort(sample(0:60, sample(1:70, 1), replace = TRUE))
    for (target in c(-1, 0:61)) expect_equal(exponential_search(xs, target), binary_search(xs, target))
  }
})

test_that("exponential_search rejects a bad target", {
  expect_error(exponential_search(c(1, 2), c(1, 2)), class = "tutorial_value_error")
})
