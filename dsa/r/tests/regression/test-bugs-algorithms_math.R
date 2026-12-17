# Regression: named bugs in the math lessons.
#
# Author: Animesh Kumar Dubey

test_that("gcd is never negative", {
  expect_identical(gcd(-12, 18), 6)
  expect_identical(gcd(12, -18), 6)
})

test_that("lcm divides before multiplying and stays exact above 2^31", {
  expect_identical(lcm(123456, 789012), 8117355456)
})

test_that("lcm(0, 0) is 0, not a division by gcd(0, 0) = 0", {
  expect_identical(lcm(0, 0), 0)
})

test_that("sieve includes n itself when it is prime", {
  expect_identical(tail(sieve(97), 1), 97)
})

test_that("fast_power never returns a negative residue", {
  expect_identical(fast_power(-2, 3, 5), 2)
})

test_that("fast_power with modulus 1 returns 0, not 1", {
  expect_identical(fast_power(5, 0, 1), 0)
})

test_that("fast_power with R integer inputs does not overflow to NA", {
  expect_identical(fast_power(123456789L, 987654321L, 1000003L), 943623)
})

test_that("mod_inverse normalises a negative coefficient", {
  expect_identical(mod_inverse(-3, 11), 7)
  expect_identical(mod_inverse(3, 11), 4)   # extended Euclid gives -7 before normalising
})

test_that("mod_inverse fails when no inverse exists instead of returning 0 or 1", {
  expect_error(mod_inverse(2, 4), class = "tutorial_value_error")
})
