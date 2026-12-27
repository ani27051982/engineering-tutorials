# Unit tests: algorithms/sorting/radixsort (radix_sort, radix_sort_by_key)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(radix_sort, "radix_sort")

test_that("radix_sort handles negatives, multi-digit keys and zero span", {
  expect_equal(radix_sort(c(170, 45, 75, -90, 802, 24, 2, 66)), c(-90, 2, 24, 45, 66, 75, 170, 802))
  expect_equal(radix_sort(c(-7, -7, -7)), c(-7, -7, -7))   # max - min = 0: still one pass
  expect_equal(radix_sort(c(10, 1, 100, 1000)), c(1, 10, 100, 1000))
})

test_that("radix_sort is exact for keys a 32-bit integer cannot hold", {
  xs <- c(1e9, -1e9, 0, 999999999, -999999999)
  expect_equal(radix_sort(xs), sort(xs))
})

test_that("radix_sort rejects non-whole numbers", {
  expect_error(radix_sort(c(1.5, 2)), class = "tutorial_value_error")
  expect_error(radix_sort_by_key(list(list(0.5, "a"))), class = "tutorial_value_error")
})

test_that("radix_sort_by_key is stable", {
  records <- list(list(45, "e"), list(-5, "d"), list(45, "b"), list(-5, "a"))
  expect_identical(radix_sort_by_key(records), list(list(-5, "d"), list(-5, "a"), list(45, "e"), list(45, "b")))
  expect_identical(radix_sort_by_key(NULL), list())
})

test_that("radix_sort sorts keys whose range is wider than 2^53", {
  # max - min reaches 2^54, where neighbouring whole numbers share one double.
  big <- 2^53 - 1
  expect_identical(radix_sort(c(big, big - 1, -big, 0, big - 3, 1 - big)), c(-big, 1 - big, 0, big - 3, big - 1, big))
  records <- list(list(big, "b"), list(-big, "z"), list(big, "a"), list(-big, "y"))
  expect_identical(radix_sort_by_key(records), records[c(2, 4, 1, 3)])
})
