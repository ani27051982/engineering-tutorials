# Unit tests: algorithms/sorting/selectionsort (selection_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(selection_sort, "selection_sort")

test_that("selection_sort handles two elements and all-equal input", {
  expect_equal(selection_sort(c(2, 1)), c(1, 2))
  expect_equal(selection_sort(rep(4, 6)), rep(4, 6))
})

test_that("selection_sort sorts fractional values", {
  expect_equal(selection_sort(c(0.5, -1.25, 0.25)), c(-1.25, 0.25, 0.5))
})
