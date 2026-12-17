# Unit tests: algorithms/sorting/heapsort (heap_sort)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(heap_sort, "heap_sort")

test_that("heap_sort handles non-integer values", {
  expect_equal(heap_sort(c(2.5, -0.5, 1.25)), c(-0.5, 1.25, 2.5))
})
