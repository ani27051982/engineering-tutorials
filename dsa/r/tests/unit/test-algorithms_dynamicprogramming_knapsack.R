# Unit tests: algorithms/dynamicprogramming/knapsack (knapsack)
#
# Author: Animesh Kumar Dubey

test_that("knapsack takes each item at most once", {
  expect_equal(knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7), 9)
  expect_equal(knapsack(c(2), c(3), 10), 3)  # unbounded knapsack would say 15
  expect_equal(knapsack(numeric(0), numeric(0), 5), 0)
  expect_error(knapsack(c(1, 2), c(1), 3), class = "tutorial_value_error")
})
