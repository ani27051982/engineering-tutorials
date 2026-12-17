# Unit tests: datastructures/rangequery (FenwickTree)
#
# Author: Animesh Kumar Dubey

test_that("prefix sums include the end index", {
  ft <- FenwickTree$new(c(3, 2, -1, 6, 5))
  expect_equal(ft$prefix_sum(0), 3)
  expect_equal(ft$prefix_sum(2), 4)
  expect_equal(ft$prefix_sum(4), 15)
  expect_equal(ft$range_sum(1, 3), 7)
  expect_equal(ft$range_sum(4, 4), 5)
})

test_that("add changes by a delta; update assigns", {
  ft <- FenwickTree$new(c(1, 1, 1, 1))
  ft$add(2, 5)
  expect_equal(ft$get(2), 6)
  expect_equal(ft$prefix_sum(3), 9)
  ft$update(2, 0)
  ft$update(2, 0)
  expect_equal(ft$get(2), 0)
  expect_equal(ft$range_sum(0, 3), 3)
  expect_equal(ft$to_list(), c(1, 1, 0, 1))
})

test_that("bad ranges and indexes are errors", {
  ft <- FenwickTree$new(c(1, 2, 3))
  expect_error(ft$prefix_sum(3), class = "tutorial_index_error")
  expect_error(ft$prefix_sum(-1), class = "tutorial_index_error")
  expect_error(ft$range_sum(2, 0), class = "tutorial_index_error")
  expect_error(ft$add(5, 1), class = "tutorial_index_error")
  expect_error(ft$update(-1, 1), class = "tutorial_index_error")
  expect_error(ft$get(3), class = "tutorial_index_error")
  expect_error(ft$add(0, c(1, 2)), class = "tutorial_value_error")
  empty <- FenwickTree$new()
  expect_equal(empty$size(), 0)
  expect_error(empty$prefix_sum(0), class = "tutorial_index_error")
})

test_that("lowbit is the lowest set bit", {
  expect_equal(ds_lowbit(12), 4)
  expect_equal(ds_lowbit(7), 1)
  expect_equal(ds_lowbit(16), 16)
})

test_that("the O(n) build matches cumulative sums for many lengths", {
  set.seed(2)
  for (n in c(1, 3, 8, 13, 64)) {
    xs <- sample(-9:9, n, replace = TRUE)
    ft <- FenwickTree$new(xs)
    expect_equal(vapply(0:(n - 1), ft$prefix_sum, numeric(1)), cumsum(as.numeric(xs)))
  }
})
