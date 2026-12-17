# Unit tests: algorithms/backtracking/permutations (permutations)
#
# Author: Animesh Kumar Dubey

test_that("permutations of sorted input are in lexicographic order", {
  expect_identical(permutations(c(1, 2, 3)),
                   list(c(1, 2, 3), c(1, 3, 2), c(2, 1, 3), c(2, 3, 1), c(3, 1, 2), c(3, 2, 1)))
})

test_that("permutations follow position order, not value order", {
  expect_identical(permutations(c(3, 1, 2))[1:3], list(c(3, 1, 2), c(3, 2, 1), c(1, 3, 2)))
})

test_that("permutations keep duplicates and handle empty input", {
  expect_length(permutations(c(1, 1, 2)), 6)
  expect_identical(permutations(numeric(0)), list(numeric(0)))
  expect_identical(permutations(list()), list(numeric(0)))
  expect_identical(permutations(5), list(5))
})

test_that("permutations work on strings and count n!", {
  expect_identical(permutations(c("a", "b")), list(c("a", "b"), c("b", "a")))
  expect_length(permutations(1:5), 120)
  expect_equal(anyDuplicated(permutations(1:5)), 0L)
})

test_that("permutations reject NA", {
  expect_error(permutations(c(1, NA)), class = "tutorial_value_error")
})
