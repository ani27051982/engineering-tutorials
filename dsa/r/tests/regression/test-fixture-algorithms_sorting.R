# Regression: dsa/fixtures/regression/algorithms/sorting.json against every
# EXISTING sort. A new sort gets its own file that calls
# expect_sorts_like_fixture(new_sort, "new_sort") (tests/helpers.R) instead
# of growing this table.
#
# Author: Animesh Kumar Dubey

sorters <- list(insertion_sort = insertion_sort, merge_sort = merge_sort,
                quick_sort = quick_sort, heap_sort = heap_sort, counting_sort = counting_sort)

test_that("sorting.json has cases", {
  expect_gt(length(read_fixture("algorithms/sorting.json")$cases), 0)
})

for (name in names(sorters)) {
  test_that(paste("sorting fixture:", name), {
    expect_sorts_like_fixture(sorters[[name]], name)
  })
}
