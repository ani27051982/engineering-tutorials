# Unit tests: algorithms/math/modularinverse (mod_inverse)
#
# Author: Animesh Kumar Dubey

test_that("mod_inverse finds x with a * x = 1 (mod m)", {
  expect_identical(mod_inverse(3, 11), 4)
  expect_identical(mod_inverse(10, 17), 12)
  expect_identical(mod_inverse(7, 1000003), 714288)
  expect_identical(mod_inverse(1, 2), 1)
})

test_that("mod_inverse reduces negative and large a first", {
  expect_identical(mod_inverse(-3, 11), 7)
  expect_identical(mod_inverse(14, 11), 4)
})

test_that("mod_inverse fails when no inverse exists or m < 2", {
  expect_error(mod_inverse(2, 4), class = "tutorial_value_error")
  expect_error(mod_inverse(6, 9), class = "tutorial_value_error")
  expect_error(mod_inverse(0, 5), class = "tutorial_value_error")
  expect_error(mod_inverse(5, 1), class = "tutorial_value_error")
  expect_error(mod_inverse(5, 0), class = "tutorial_value_error")
  expect_error(mod_inverse(1.5, 7), class = "tutorial_value_error")
})

test_that("mod_inverse times a is 1 for every unit modulo 26", {
  for (a in 1:25) {
    if (gcd(a, 26) == 1) expect_identical((a * mod_inverse(a, 26)) %% 26, 1)
  }
})

test_that("mod_inverse is exact for moduli up to 2^53 - 1", {
  m <- 2^53 - 1
  expect_identical(mod_inverse(m - 1, m), m - 1)   # (-1) * (-1) = 1
  expect_identical(mod_inverse(-3, m), 3002399751580330)
  expect_identical(mod_inverse(2, m), 2^52)
  expect_identical(mod_inverse(5, m), 7205759403792793)
})
