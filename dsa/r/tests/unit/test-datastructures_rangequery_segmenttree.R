# Unit tests: datastructures/rangequery (SegmentTree)
#
# Author: Animesh Kumar Dubey

test_that("range sum and range min over inclusive ranges", {
  st <- SegmentTree$new(c(5, 2, 8, 1, 9))
  expect_equal(st$range_sum(0, 4), 25)
  expect_equal(st$range_sum(1, 3), 11)
  expect_equal(st$range_sum(2, 2), 8)
  expect_equal(st$range_min(0, 2), 2)
  expect_equal(st$range_min(3, 4), 1)
  expect_equal(st$size(), 5)
  expect_equal(st$to_list(), c(5, 2, 8, 1, 9))
})

test_that("update assigns, it does not add", {
  st <- SegmentTree$new(c(1, 2, 3))
  st$update(1, 10)
  st$update(1, 10)
  expect_equal(st$get(1), 10)
  expect_equal(st$range_sum(0, 2), 14)
  st$update(2, -5)
  expect_equal(st$range_min(0, 2), -5)
})

test_that("bad ranges and indexes are errors, including on an empty tree", {
  st <- SegmentTree$new(c(4, 5, 6))
  expect_error(st$range_sum(2, 1), class = "tutorial_index_error")
  expect_error(st$range_sum(-1, 1), class = "tutorial_index_error")
  expect_error(st$range_min(0, 3), class = "tutorial_index_error")
  expect_error(st$update(3, 1), class = "tutorial_index_error")
  expect_error(st$get(-1), class = "tutorial_index_error")
  expect_error(st$update(0, "x"), class = "tutorial_value_error")
  empty <- SegmentTree$new(list())
  expect_equal(empty$size(), 0)
  expect_equal(empty$to_list(), numeric(0))
  expect_error(empty$range_sum(0, 0), class = "tutorial_index_error")
  expect_error(SegmentTree$new(c(1, NA)), class = "tutorial_value_error")
})

test_that("agrees with brute force for every range, any length", {
  set.seed(9)
  for (n in c(1, 2, 7, 11, 16)) {
    xs <- sample(-20:20, n, replace = TRUE)
    st <- SegmentTree$new(xs)
    for (l in 0:(n - 1)) for (r in l:(n - 1)) {
      expect_equal(st$range_sum(l, r), sum(xs[(l + 1):(r + 1)]))
      expect_equal(st$range_min(l, r), min(xs[(l + 1):(r + 1)]))
    }
  }
})
