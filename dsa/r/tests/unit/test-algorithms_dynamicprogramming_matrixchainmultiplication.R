# Unit tests: algorithms/dynamicprogramming/matrixchainmultiplication (matrix_chain)
#
# Author: Animesh Kumar Dubey

test_that("matrix_chain handles one and two matrices", {
  expect_identical(matrix_chain(c(10, 20)), list(cost = 0, parenthesization = "A1"))
  expect_identical(matrix_chain(c(10, 20, 30)), list(cost = 6000, parenthesization = "(A1A2)"))
})

test_that("matrix_chain finds the CLRS optimum", {
  result <- matrix_chain(c(30, 35, 15, 5, 10, 20, 25))
  expect_identical(result$cost, 15125)
  expect_identical(result$parenthesization, "((A1(A2A3))((A4A5)A6))")
})

test_that("matrix_chain breaks ties with the smallest split", {
  expect_identical(matrix_chain(c(10, 10, 10, 10))$parenthesization, "(A1(A2A3))")
  expect_identical(matrix_chain(c(2, 2, 2, 2, 2))$parenthesization, "(A1(A2(A3A4)))")
})

test_that("matrix_chain accepts a list and rejects too few or non-positive dimensions", {
  expect_identical(matrix_chain(list(1L, 2L, 3L))$cost, 6)
  expect_error(matrix_chain(numeric(0)), class = "tutorial_value_error")
  expect_error(matrix_chain(5), class = "tutorial_value_error")
  expect_error(matrix_chain(c(10, 0, 5)), class = "tutorial_value_error")
  expect_error(matrix_chain(c(10, -2, 5)), class = "tutorial_value_error")
  expect_error(matrix_chain(c(10, 2.5, 5)), class = "tutorial_value_error")
})

test_that("matrix_chain keeps the cheap order when another split costs far more than 2^53", {
  d <- 2^22   # A2A3 alone would cost 2^66
  expect_identical(matrix_chain(c(1, d, d, d)), list(cost = 2^45, parenthesization = "((A1A2)A3)"))
})

test_that("matrix_chain refuses a minimum cost above 2^53 - 1 instead of rounding it", {
  expect_error(matrix_chain(c(300007, 300007, 300007)), class = "tutorial_value_error")
})
