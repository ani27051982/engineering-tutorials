# Regression: named bugs in the bit-manipulation lessons.
#
# Author: Animesh Kumar Dubey

test_that("count_set_bits rejects negative input instead of looping forever", {
  expect_error(count_set_bits(-1), class = "tutorial_value_error")
})

test_that("is_power_of_two says FALSE for 0 and for -2^31", {
  # Bug: `n & (n - 1) == 0` alone says 0 is a power of two; -2^31 is NA in R.
  expect_false(is_power_of_two(0))
  expect_false(is_power_of_two(-2147483648))
})

test_that("single_number starts the XOR accumulator at 0", {
  # Bug: starting at the first element and XOR-ing it again cancels it.
  expect_identical(single_number(c(5, 3, 3)), 5)
})

test_that("single_number survives XOR results with the -2^31 bit pattern", {
  # Bug (R-specific): bitwXor(-1L, 2147483647L) is NA.
  expect_identical(single_number(c(-1, 2147483647, 1, -1, 2147483647)), 1)
})

test_that("bitmask_subsets reads bit i for items[i] and includes the full set", {
  # Bugs: reading bit n-1-i reverses element order; `mask < 2^n - 1` drops the full set.
  result <- bitmask_subsets(c(1, 2, 3))
  expect_identical(result[[2]], 1)
  expect_identical(result[[8]], c(1, 2, 3))
})
