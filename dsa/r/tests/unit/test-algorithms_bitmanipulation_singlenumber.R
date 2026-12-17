# Unit tests: algorithms/bitmanipulation/singlenumber (single_number)
#
# Author: Animesh Kumar Dubey

test_that("single_number finds the unpaired value", {
  expect_identical(single_number(c(2, 2, 1)), 1)
  expect_identical(single_number(c(4, 1, 2, 1, 2)), 4)
  expect_identical(single_number(1), 1)
  expect_identical(single_number(c(0, 7, 7)), 0)
})

test_that("single_number handles negatives and the 32-bit extremes", {
  expect_identical(single_number(c(-3, 5, 5)), -3)
  expect_identical(single_number(c(-1, -1, -2147483647)), -2147483647)
  # -1 XOR (2^31 - 1) is the bit pattern of -2^31, NA for bitwXor() in R.
  expect_identical(single_number(c(-1, 2147483647, 6, -1, 2147483647)), 6)
  expect_identical(single_number(list(9L, 3L, 9L)), 3)
})

test_that("single_number rejects empty and non-32-bit input", {
  expect_error(single_number(numeric(0)), class = "tutorial_value_error")
  expect_error(single_number(c(1, 2^31)), class = "tutorial_value_error")
  expect_error(single_number(c(1.5, 1.5, 2)), class = "tutorial_value_error")
})
