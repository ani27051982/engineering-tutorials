# Regression: dsa/fixtures/regression/algorithms/sorting.json ("cases") against
# algorithms/sorting/selectionsort (selection_sort). The newer keys (extra_cases,
# wide_range_cases, stability_cases) are replayed for every sort in
# test-fixture-algorithms_sorting_extended.R.
#
# Author: Animesh Kumar Dubey

test_that("sorting fixture: selection_sort", {
  expect_sorts_like_fixture(selection_sort, "selection_sort")
})
