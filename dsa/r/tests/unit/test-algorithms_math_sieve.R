# Unit tests: algorithms/math/sieve (sieve)
#
# Author: Animesh Kumar Dubey

test_that("sieve lists the primes up to and including n", {
  expect_identical(sieve(10), c(2, 3, 5, 7))
  expect_identical(sieve(2), 2)
  expect_identical(sieve(97)[25], 97)
  expect_length(sieve(1000), 168)
})

test_that("sieve returns numeric(0) below 2, negatives included", {
  expect_identical(sieve(1), numeric(0))
  expect_identical(sieve(0), numeric(0))
  expect_identical(sieve(-5), numeric(0))
})

test_that("sieve agrees with trial division", {
  is_prime <- function(k) k >= 2 && all(k %% seq_len(floor(sqrt(k)))[-1] != 0)
  expect_identical(sieve(200), as.numeric(Filter(is_prime, 1:200)))
})

test_that("sieve rejects non-whole numbers", {
  expect_error(sieve(10.5), class = "tutorial_value_error")
  expect_error(sieve("10"), class = "tutorial_value_error")
})
