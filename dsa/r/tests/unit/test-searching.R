# Unit tests: algorithms/searching

test_that("linear_search works on unsorted input", {
  expect_equal(linear_search(c(4, 2, 7, 2), 2), 1)
  expect_equal(linear_search(c(4, 2, 7), 9), -1)
  expect_equal(linear_search(numeric(0), 1), -1)
})

test_that("binary_search returns the leftmost index", {
  expect_equal(binary_search(c(1, 2, 2, 2, 3), 2), 1)
  expect_equal(binary_search(c(1, 3, 5), 5), 2)
  expect_equal(binary_search(c(1, 3, 5), 4), -1)
  expect_equal(binary_search(numeric(0), 4), -1)
})

test_that("lower_bound returns the insertion point", {
  xs <- c(1, 3, 3, 5)
  expect_equal(lower_bound(xs, 0), 0)
  expect_equal(lower_bound(xs, 3), 1)
  expect_equal(lower_bound(xs, 4), 3)
  expect_equal(lower_bound(xs, 6), 4)
})

test_that("binary_search agrees with linear_search on sorted random data", {
  set.seed(7)
  xs <- sort(sample(0:30, 25, replace = TRUE))
  for (target in -1:31) expect_equal(binary_search(xs, target), linear_search(xs, target))
})

test_that("search_rotated finds every element of a rotated array", {
  xs <- c(4, 5, 6, 7, 0, 1, 2)
  for (k in seq_along(xs)) expect_equal(search_rotated(xs, xs[k]), k - 1)
  expect_equal(search_rotated(xs, 3), -1)
  expect_equal(search_rotated(c(1, 2, 3), 3), 2)  # rotation by zero
  expect_equal(search_rotated(numeric(0), 1), -1)
})

test_that("integer_sqrt is floor(sqrt(n))", {
  for (n in c(0:50, 99, 100, 101, 2^40)) expect_equal(integer_sqrt(n), floor(sqrt(n)))
  expect_error(integer_sqrt(-1), class = "tutorial_value_error")
  expect_error(integer_sqrt(2.5), class = "tutorial_value_error")
})
