# Unit tests: algorithms/bitmanipulation/bitmasksubsets (bitmask_subsets)
#
# Author: Animesh Kumar Dubey

test_that("bitmask_subsets lists subsets in mask order", {
  expect_identical(bitmask_subsets(c(1, 2, 3)),
                   list(numeric(0), 1, 2, c(1, 2), 3, c(1, 3), c(2, 3), c(1, 2, 3)))
  expect_identical(bitmask_subsets(c(3, 1, 2))[[4]], c(3, 1))
})

test_that("bitmask_subsets includes the full set and keeps duplicates", {
  result <- bitmask_subsets(1:4)
  expect_length(result, 16)
  expect_identical(result[[16]], c(1, 2, 3, 4))
  expect_identical(bitmask_subsets(c(2, 2)), list(numeric(0), 2, 2, c(2, 2)))
})

test_that("bitmask_subsets handles empty input and strings", {
  expect_identical(bitmask_subsets(list()), list(numeric(0)))
  expect_identical(bitmask_subsets(c("a", "b"))[[4]], c("a", "b"))
})

test_that("bitmask_subsets refuses more than 20 items", {
  expect_length(bitmask_subsets(1:10), 1024)
  expect_error(bitmask_subsets(0:20), class = "tutorial_value_error")
  expect_error(bitmask_subsets(c(1, NA)), class = "tutorial_value_error")
})
