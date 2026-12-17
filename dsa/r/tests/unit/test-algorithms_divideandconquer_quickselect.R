# Unit tests: algorithms/divideandconquer/quickselect (quickselect)
#
# Author: Animesh Kumar Dubey

test_that("quickselect finds the k-th smallest with 1-based k", {
  expect_identical(quickselect(c(3, 2, 1, 5, 6, 4), 2), 2)
  expect_identical(quickselect(c(9, -3, 7, 0), 1), -3)
  expect_identical(quickselect(c(9, -3, 7, 0), 4), 9)
  expect_identical(quickselect(42, 1), 42)
})

test_that("quickselect counts duplicates separately", {
  expect_identical(quickselect(c(3, 2, 3, 1, 2, 4, 5, 5, 6), 4), 3)
  expect_identical(quickselect(c(5, 5, 5), 2), 5)
})

test_that("quickselect agrees with sort() for every k", {
  set.seed(21)
  for (trial in 1:15) {
    xs <- sample(-20:20, sample(1:25, 1), replace = TRUE)
    for (k in seq_along(xs)) expect_identical(quickselect(xs, k), as.numeric(sort(xs)[k]))
  }
})

test_that("quickselect works on a copy and rejects k out of range", {
  xs <- c(4, 3, 2, 1)
  quickselect(xs, 2)
  expect_identical(xs, c(4, 3, 2, 1))
  expect_error(quickselect(c(1, 2, 3), 0), class = "tutorial_value_error")
  expect_error(quickselect(c(1, 2, 3), 4), class = "tutorial_value_error")
  expect_error(quickselect(numeric(0), 1), class = "tutorial_value_error")
  expect_error(quickselect(c(1, 2), 1.5), class = "tutorial_value_error")
})
