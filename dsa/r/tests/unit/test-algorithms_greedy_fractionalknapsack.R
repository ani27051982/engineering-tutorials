# Unit tests: algorithms/greedy/fractionalknapsack (fractional_knapsack)
#
# Author: Animesh Kumar Dubey

test_that("fractional_knapsack fills by value/weight ratio and splits the last item", {
  expect_equal(fractional_knapsack(c(10, 20, 30), c(60, 100, 120), 50), 240)
  expect_equal(fractional_knapsack(c(4, 1, 3, 2), c(8, 7, 9, 1), 5), 18)
  expect_equal(fractional_knapsack(c(5), c(10), 4), 8)
})

test_that("fractional_knapsack uses real division for fractions", {
  expect_equal(fractional_knapsack(c(3), c(10), 1), 10 / 3, tolerance = 1e-12)
})

test_that("fractional_knapsack handles zero capacity, empty input and zero values", {
  expect_identical(fractional_knapsack(c(1, 2), c(10, 20), 0), 0)
  expect_identical(fractional_knapsack(numeric(0), numeric(0), 10), 0)
  expect_equal(fractional_knapsack(c(3, 2), c(0, 5), 4), 5)
  expect_equal(fractional_knapsack(c(1, 2, 3), c(6, 10, 12), 100), 28)
})

test_that("fractional_knapsack rejects mismatched lengths and bad numbers", {
  expect_error(fractional_knapsack(c(1, 2), c(1), 3), class = "tutorial_value_error")
  expect_error(fractional_knapsack(c(1), c(1), -1), class = "tutorial_value_error")
  expect_error(fractional_knapsack(c(0, 2), c(5, 5), 3), class = "tutorial_value_error")
  expect_error(fractional_knapsack(c(1), c(-1), 1), class = "tutorial_value_error")
})

test_that("more_order_by_ratio_desc sorts exactly and keeps lower index first on ties", {
  expect_identical(more_order_by_ratio_desc(c(2, 4, 6), c(4, 8, 12)), 1:3)
  expect_identical(more_order_by_ratio_desc(c(4, 1, 3, 2), c(8, 7, 9, 1)), c(2L, 3L, 1L, 4L))
})
