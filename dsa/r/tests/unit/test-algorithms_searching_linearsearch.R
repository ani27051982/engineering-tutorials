# Unit tests: algorithms/searching/linearsearch (linear_search)
#
# Author: Animesh Kumar Dubey

test_that("linear_search works on unsorted input", {
  expect_equal(linear_search(c(4, 2, 7, 2), 2), 1)
  expect_equal(linear_search(c(4, 2, 7), 9), -1)
  expect_equal(linear_search(numeric(0), 1), -1)
})
