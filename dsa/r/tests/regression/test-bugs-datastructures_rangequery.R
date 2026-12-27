# Regression: named bugs in the segment tree and Fenwick tree (contract section 11).
#
# Author: Animesh Kumar Dubey

test_that("segment_tree_update_is_assignment_not_increment", {
  st <- SegmentTree$new(c(1, 2, 3))
  st$update(0, 5)
  st$update(0, 5)
  expect_equal(st$range_sum(0, 2), 10)
  expect_equal(st$get(0), 5)
})

test_that("fenwick_prefix_sum_is_inclusive", {
  ft <- FenwickTree$new(c(4, 1, 7))
  expect_equal(ft$prefix_sum(0), 4)       # not 0
  expect_equal(ft$prefix_sum(2), 12)
  expect_equal(ft$range_sum(0, 0), 4)
})

test_that("fenwick_update_delta_needs_64_bits", {
  # Bug: value - a[i] in 32-bit integers; the change from -2e9 to 2e9 is NA in
  # R (and wraps elsewhere), so every later sum is wrong.
  ft <- FenwickTree$new(c(-2000000000L, 1L))
  ft$update(0, 2000000000L)
  expect_identical(ft$prefix_sum(0), 2e9)
  expect_identical(ft$range_sum(0, 1), 2000000001)
})

test_that("range_query_non_power_of_two_length", {
  for (xs in list(c(7, 3, 9, 1, 8, 2, 6), c(3, 2, -1, 6, 5, 4, -3, 3, 7, 2, 3))) {
    st <- SegmentTree$new(xs)
    ft <- FenwickTree$new(xs)
    n <- length(xs)
    expect_equal(st$range_sum(0, n - 1), sum(xs))
    expect_equal(ft$range_sum(0, n - 1), sum(xs))
    expect_equal(st$range_min(n - 2, n - 1), min(xs[(n - 1):n]))
    expect_equal(ft$range_sum(n - 1, n - 1), xs[n])
  }
})
