# Unit tests: algorithms/sorting/quicksort (quick_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(quick_sort, "quick_sort")

test_that("quick_sort handles non-integer values", {
  expect_equal(quick_sort(c(2.5, -0.5, 1.25)), c(-0.5, 1.25, 2.5))
})
