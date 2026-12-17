# Unit tests: algorithms/math/fastpower (fast_power)
#
# Author: Animesh Kumar Dubey

test_that("fast_power computes base^exp mod m", {
  expect_identical(fast_power(2, 10, 1000), 24)
  expect_identical(fast_power(3, 200, 13), 9)
  expect_identical(fast_power(123456789, 987654321, 1000003), 943623)
  expect_identical(fast_power(2, 62, 94906265), 22169369)
})

test_that("fast_power handles exponent 0, base 0, modulus 1 and negative bases", {
  expect_identical(fast_power(2, 0, 7), 1)
  expect_identical(fast_power(0, 0, 7), 1)
  expect_identical(fast_power(0, 5, 7), 0)
  expect_identical(fast_power(5, 3, 1), 0)
  expect_identical(fast_power(-2, 3, 5), 2)
  expect_identical(fast_power(-7, 2, 10), 9)
})

test_that("fast_power accepts R integers without overflowing", {
  expect_identical(fast_power(10L, 18L, 1000003L), 999976)
})

test_that("fast_power rejects a negative exponent and moduli out of range", {
  expect_error(fast_power(2, -1, 5), class = "tutorial_value_error")
  expect_error(fast_power(2, 3, 0), class = "tutorial_value_error")
  expect_error(fast_power(2, 3, 94906266), class = "tutorial_value_error")
  expect_error(fast_power(2.5, 3, 5), class = "tutorial_value_error")
})
