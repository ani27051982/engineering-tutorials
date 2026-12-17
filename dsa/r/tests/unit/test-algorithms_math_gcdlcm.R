# Unit tests: algorithms/math/gcdlcm (gcd, lcm)
#
# Author: Animesh Kumar Dubey

test_that("gcd follows Euclid and is never negative", {
  expect_identical(gcd(12, 18), 6)
  expect_identical(gcd(18, 12), 6)
  expect_identical(gcd(-12, 18), 6)
  expect_identical(gcd(-4, -6), 2)
  expect_identical(gcd(17, 13), 1)
})

test_that("gcd handles zeros", {
  expect_identical(gcd(0, 0), 0)
  expect_identical(gcd(0, 5), 5)
  expect_identical(gcd(-7, 0), 7)
})

test_that("lcm divides first and stays exact beyond 32 bits", {
  expect_identical(lcm(4, 6), 12)
  expect_identical(lcm(-4, -6), 12)
  expect_identical(lcm(123456, 789012), 8117355456)
  expect_identical(lcm(0, 5), 0)
  expect_identical(lcm(0, 0), 0)
})

test_that("gcd and lcm reject non-whole numbers", {
  expect_error(gcd(1.5, 2), class = "tutorial_value_error")
  expect_error(lcm("4", 6), class = "tutorial_value_error")
  expect_error(gcd(c(1, 2), 3), class = "tutorial_value_error")
})
