# Regression: ../fixtures/regression/sorting.json for every sorting function.

fixture <- read_fixture("sorting")
sorters <- list(insertion_sort = insertion_sort, merge_sort = merge_sort,
                quick_sort = quick_sort, heap_sort = heap_sort, counting_sort = counting_sort)

for (case in fixture$cases) {
  test_that(paste("sorting fixture:", case$name), {
    for (name in names(sorters)) {
      expect_equal(sorters[[name]](case$input), normalize_value(case$expected), label = name)
    }
  })
}
