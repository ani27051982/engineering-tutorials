# Unit tests: algorithms/dynamicprogramming/coinchange (coin_change)
#
# Author: Animesh Kumar Dubey

test_that("coin_change finds the optimum where greedy fails", {
  expect_equal(coin_change(c(1, 3, 4), 6), 2)
  expect_equal(coin_change(c(1, 2, 5), 11), 3)
  expect_equal(coin_change(c(2), 3), -1)
  expect_equal(coin_change(c(7), 0), 0)
  expect_equal(coin_change(numeric(0), 5), -1)
  expect_error(coin_change(c(0, 1), 3), class = "tutorial_value_error")
})
