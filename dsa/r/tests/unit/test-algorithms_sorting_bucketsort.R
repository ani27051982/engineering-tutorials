# Unit tests: algorithms/sorting/bucketsort (bucket_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(bucket_sort, "bucket_sort")

test_that("bucket_sort puts the maximum in the last bucket, not one past it", {
  expect_equal(bucket_sort(c(9, 0, 9, 5)), c(0, 5, 9, 9))
  expect_equal(bucket_sort(c(2, 1)), c(1, 2))
})

test_that("bucket_sort handles all-equal input and skewed data", {
  expect_equal(bucket_sort(rep(3, 5)), rep(3, 5))
  expect_equal(bucket_sort(c(1, 2, 3, 1e9)), c(1, 2, 3, 1e9))  # everything but one in bucket 0
})

test_that("bucket_sort keeps the maximum in the last bucket when rounding lifts the index to n", {
  expect_identical(bucket_sort(c(2^53, 0, 5)), c(0, 5, 2^53))
  expect_identical(bucket_sort(c(1e17, -1e17, 1, -1, 0)), c(-1e17, -1, 0, 1, 1e17))
})

test_that("bucket_sort also sorts fractional values", {
  expect_equal(bucket_sort(c(0.78, 0.17, 0.39, 0.26, 0.72)), c(0.17, 0.26, 0.39, 0.72, 0.78))
})
