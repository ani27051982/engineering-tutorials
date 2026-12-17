# Unit tests: algorithms/dynamicprogramming/fibonacci (fibonacci, fibonacci_memo, fibonacci_bottom_up)
#
# Author: Animesh Kumar Dubey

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
