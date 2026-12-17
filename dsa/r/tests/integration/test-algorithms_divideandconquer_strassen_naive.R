# Integration: Strassen's product agrees with the schoolbook triple loop and
# with R's built-in %*% on seeded random shapes.
#
# Author: Animesh Kumar Dubey

#' Schoolbook matrix product, O(r * k * c): the obviously correct oracle.
more_int_naive_multiply <- function(a, b) {
  out <- matrix(0, nrow(a), ncol(b))
  for (i in seq_len(nrow(a))) for (j in seq_len(ncol(b))) {
    total <- 0
    for (k in seq_len(ncol(a))) total <- total + a[i, k] * b[k, j]
    out[i, j] <- total
  }
  out
}

test_that("strassen equals the naive product on random shapes up to 9x9", {
  set.seed(1001)
  for (trial in 1:25) {
    r <- sample(1:9, 1); k <- sample(1:9, 1); c <- sample(1:9, 1)
    a <- matrix(sample(-20:20, r * k, replace = TRUE), r, k)
    b <- matrix(sample(-20:20, k * c, replace = TRUE), k, c)
    expect_identical(strassen(a, b), more_int_naive_multiply(a, b))
    expect_equal(strassen(a, b), a %*% b)
  }
})

test_that("strassen with an identity matrix returns the other operand", {
  b <- matrix(as.numeric(1:25), 5, 5)
  expect_identical(strassen(diag(5), b), b)
  expect_identical(strassen(b, diag(5)), b)
})
