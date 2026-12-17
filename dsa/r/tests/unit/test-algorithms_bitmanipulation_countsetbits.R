# Unit tests: algorithms/bitmanipulation/countsetbits (count_set_bits)
#
# Author: Animesh Kumar Dubey

test_that("count_set_bits counts 1 bits", {
  expect_identical(count_set_bits(0), 0)
  expect_identical(count_set_bits(1), 1)
  expect_identical(count_set_bits(255), 8)
  expect_identical(count_set_bits(682), 5)
  expect_identical(count_set_bits(2^30), 1)
  expect_identical(count_set_bits(2^31 - 1), 31)
})

test_that("count_set_bits agrees with intToBits", {
  for (n in c(3, 7, 1023, 123456789, 2147483646)) {
    expect_identical(count_set_bits(n), as.numeric(sum(as.integer(intToBits(n)))))
  }
})

test_that("count_set_bits rejects values outside [0, 2^31) before any bit operation", {
  expect_error(count_set_bits(-1), class = "tutorial_value_error")
  expect_error(count_set_bits(2^31), class = "tutorial_value_error")
  expect_error(count_set_bits(1.5), class = "tutorial_value_error")
  expect_error(count_set_bits("3"), class = "tutorial_value_error")
})
