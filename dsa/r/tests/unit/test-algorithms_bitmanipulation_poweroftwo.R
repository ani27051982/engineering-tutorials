# Unit tests: algorithms/bitmanipulation/poweroftwo (is_power_of_two)
#
# Author: Animesh Kumar Dubey

test_that("is_power_of_two accepts every power of two up to 2^30", {
  for (k in 0:30) expect_true(is_power_of_two(2^k), label = paste("2 ^", k))
})

test_that("is_power_of_two rejects zero, negatives and other numbers", {
  expect_false(is_power_of_two(0))
  expect_false(is_power_of_two(-1))
  expect_false(is_power_of_two(-2))
  expect_false(is_power_of_two(-2^31))   # NA as an R integer: must not reach bitwAnd
  expect_false(is_power_of_two(6))
  expect_false(is_power_of_two(2^31 - 1))
})

test_that("is_power_of_two rejects non-integers and out-of-range input", {
  expect_error(is_power_of_two(2.5), class = "tutorial_value_error")
  expect_error(is_power_of_two(2^31), class = "tutorial_value_error")
  expect_error(is_power_of_two(NA), class = "tutorial_value_error")
})
