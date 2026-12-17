# Unit tests: algorithms/backtracking/subsets (subsets)
#
# Author: Animesh Kumar Dubey

test_that("subsets come in backtracking pre-order", {
  expect_identical(subsets(c(1, 2, 3)),
                   list(numeric(0), 1, c(1, 2), c(1, 2, 3), c(1, 3), 2, c(2, 3), 3))
})

test_that("subsets keep input order and duplicates", {
  expect_identical(subsets(c(2, 2)), list(numeric(0), 2, c(2, 2), 2))
  expect_identical(subsets(c(3, 1))[[3]], c(3, 1))
})

test_that("subsets of empty input is the empty set only", {
  expect_identical(subsets(numeric(0)), list(numeric(0)))
  expect_identical(subsets(list()), list(numeric(0)))
})

test_that("subsets returns 2^n independent vectors", {
  result <- subsets(1:6)
  expect_length(result, 64)
  expect_equal(anyDuplicated(result), 0L)     # copies, not the same live vector
  expect_identical(subsets(c("x", "y"))[[3]], c("x", "y"))
})

test_that("subsets reject NA", {
  expect_error(subsets(c(NA, 1)), class = "tutorial_value_error")
})
