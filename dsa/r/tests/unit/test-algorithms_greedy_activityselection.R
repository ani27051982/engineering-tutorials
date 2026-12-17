# Unit tests: algorithms/greedy/activityselection (activity_selection)
#
# Author: Animesh Kumar Dubey

test_that("activity_selection picks by earliest finish and returns original indices", {
  acts <- list(c(1, 4), c(3, 5), c(0, 6), c(5, 7), c(3, 9), c(5, 9), c(6, 10), c(8, 11))
  expect_identical(activity_selection(acts), c(0, 3, 7))
  expect_identical(activity_selection(list(c(5, 9), c(1, 2), c(3, 4))), c(1, 2, 0))
})

test_that("activity_selection treats touching intervals as compatible", {
  expect_identical(activity_selection(list(c(1, 2), c(2, 3), c(3, 4))), c(0, 1, 2))
})

test_that("activity_selection breaks finish ties by start, then index", {
  expect_identical(activity_selection(list(c(1, 3), c(0, 3), c(3, 3), c(2, 3))), c(1, 2))
  expect_identical(activity_selection(list(c(2, 2), c(2, 2), c(1, 2), c(2, 3))), c(2, 0, 1, 3))
})

test_that("activity_selection accepts a matrix, empty input and negative times", {
  expect_identical(activity_selection(list()), numeric(0))
  expect_identical(activity_selection(rbind(c(-5, -3), c(-4, -1), c(-3, 0))), c(0, 2))
})

test_that("activity_selection rejects start after finish and malformed activities", {
  expect_error(activity_selection(list(c(1, 3), c(4, 2))), class = "tutorial_value_error")
  expect_error(activity_selection(list(c(1, 2, 3))), class = "tutorial_value_error")
  expect_error(activity_selection(cbind(1, 2, 3)), class = "tutorial_value_error")
  expect_error(activity_selection("nope"), class = "tutorial_value_error")
})
