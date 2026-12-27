# Unit tests: algorithms/divideandconquer/strassen (strassen)
#
# Author: Animesh Kumar Dubey

test_that("strassen multiplies 1x1 and 2x2 matrices", {
  expect_identical(strassen(list(3), list(-4)), matrix(-12, 1, 1))
  expect_identical(strassen(rbind(c(1, 2), c(3, 4)), rbind(c(5, 6), c(7, 8))),
                   rbind(c(19, 22), c(43, 50)))
})

test_that("strassen strips the padding for odd and rectangular shapes", {
  a <- matrix(1:9, 3, 3, byrow = TRUE)
  expect_identical(strassen(a, a), a %*% a + 0)
  expect_identical(strassen(rbind(c(1, 0, 2), c(-1, 3, 1)), rbind(c(3, 1), c(2, 1), c(1, 0))),
                   rbind(c(5, 1), c(4, 2)))
  expect_identical(dim(strassen(matrix(1, 1, 5), matrix(1, 5, 1))), c(1L, 1L))
  expect_identical(dim(strassen(matrix(1, 3, 1), matrix(1, 1, 3))), c(3L, 3L))
})

test_that("strassen agrees with %*% on seeded random matrices", {
  set.seed(77)
  for (trial in 1:10) {
    r <- sample(1:7, 1); k <- sample(1:7, 1); c <- sample(1:7, 1)
    a <- matrix(sample(-9:9, r * k, replace = TRUE), r, k)
    b <- matrix(sample(-9:9, k * c, replace = TRUE), k, c)
    expect_equal(strassen(a, b), a %*% b)
  }
})

test_that("strassen rejects empty, ragged and mismatched matrices", {
  expect_error(strassen(list(), list(1)), class = "tutorial_value_error")
  expect_error(strassen(list(list()), list(1)), class = "tutorial_value_error")
  expect_error(strassen(list(c(1, 2), 3), list(1, 2)), class = "tutorial_value_error")
  expect_error(strassen(list(c(1, 2)), list(c(1, 2))), class = "tutorial_value_error")
  expect_error(strassen(matrix(1, 0, 2), matrix(1, 2, 2)), class = "tutorial_value_error")
})

test_that("strassen refuses to round: intermediate values above 2^53 - 1 are an error", {
  # Every entry of the true product fits (the last one is -506014963777119), but M1 multiplies
  # two sums of about 1.3 * 10^8 and 7.5 * 10^7 and passes 2^53.
  a <- rbind(c(66605591, 64311567), c(-31047581, 62915425))
  b <- rbind(c(57947497, 50193224), c(-5607685, 16726633))
  expect_error(strassen(a, b), class = "tutorial_value_error")
  m <- 3e7   # entries up to 3 * 10^7 are always safe for a 2 x 2 product
  expect_identical(strassen(matrix(m, 2, 2), matrix(m, 2, 2)), matrix(2 * m * m, 2, 2))
})
