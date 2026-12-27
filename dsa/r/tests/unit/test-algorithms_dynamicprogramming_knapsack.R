# Unit tests: algorithms/dynamicprogramming/knapsack (knapsack)
#
# Author: Animesh Kumar Dubey

test_that("knapsack takes each item at most once", {
  expect_equal(knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7), 9)
  expect_equal(knapsack(c(2), c(3), 10), 3)  # unbounded knapsack would say 15
  expect_equal(knapsack(numeric(0), numeric(0), 5), 0)
  expect_error(knapsack(c(1, 2), c(1), 3), class = "tutorial_value_error")
})

test_that("knapsack adds integer values past the 32-bit limit", {
  # 2000000000L + 2000000000L is NA in R integer arithmetic; the table is double.
  expect_identical(knapsack(c(1L, 1L), c(2000000000L, 2000000000L), 2L), 4e9)
  expect_identical(knapsack(c(1, 1), c(2^53 - 2, 1), 2), 2^53 - 1)
})

test_that("knapsack refuses a total above 2^53 - 1 instead of rounding it", {
  # 2^53 - 1 + 2 is not a double: the sum silently becomes 2^53.
  expect_error(knapsack(c(1, 1), c(2^53 - 1, 2), 2), class = "tutorial_value_error")
})
