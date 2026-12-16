# Unit tests: algorithms/dynamicprogramming

test_that("both fibonacci versions agree with the definition", {
  expected <- c(0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55)
  for (n in 0:10) {
    expect_equal(fibonacci_memo(n), expected[n + 1])
    expect_equal(fibonacci_bottom_up(n), expected[n + 1])
  }
  expect_equal(fibonacci(70), fibonacci_memo(70))
})

test_that("fibonacci(70) is exact in a double", {
  expect_identical(fibonacci(70), 190392490709135)
  expect_lt(fibonacci(70), 2^53)
})

test_that("fibonacci rejects negative or fractional n", {
  expect_error(fibonacci(-1), class = "tutorial_value_error")
  expect_error(fibonacci_memo(1.5), class = "tutorial_value_error")
})

test_that("coin_change finds the optimum where greedy fails", {
  expect_equal(coin_change(c(1, 3, 4), 6), 2)
  expect_equal(coin_change(c(1, 2, 5), 11), 3)
  expect_equal(coin_change(c(2), 3), -1)
  expect_equal(coin_change(c(7), 0), 0)
  expect_equal(coin_change(numeric(0), 5), -1)
  expect_error(coin_change(c(0, 1), 3), class = "tutorial_value_error")
})

test_that("lcs measures the longest common subsequence", {
  expect_equal(lcs("abcde", "ace"), 3)
  expect_equal(lcs("", ""), 0)
  expect_equal(lcs("abc", "abc"), 3)
  expect_error(lcs(1, "a"), class = "tutorial_value_error")
})

test_that("knapsack takes each item at most once", {
  expect_equal(knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7), 9)
  expect_equal(knapsack(c(2), c(3), 10), 3)  # unbounded knapsack would say 15
  expect_equal(knapsack(numeric(0), numeric(0), 5), 0)
  expect_error(knapsack(c(1, 2), c(1), 3), class = "tutorial_value_error")
})
