# Regression: the newer keys of dsa/fixtures/regression/algorithms/sorting.json
# against EVERY sort the fixture names:
#   extra_cases       all names in `algorithms`
#   wide_range_cases  all names in `wide_range_algorithms` (counting sort is
#                     left out: its memory is O(max - min))
#   stability_cases   all names in `stable_algorithms`, through each sort's
#                     `<name>_by_key(records)` variant (key = first field)
# The fixture's own name lists drive the loops, so a sort added to the
# fixture without an R implementation fails here instead of being skipped.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/sorting.json")

#' The R function a fixture algorithm name refers to (fails the test if missing).
core_sort_function <- function(name) {
  expect_true(exists(name, mode = "function"), label = paste("R implements", name))
  get(name, mode = "function")
}

test_that("sorting.json lists all 11 sorts and its new keys are present", {
  expect_length(fixture$algorithms, 11)
  for (key in c("extra_cases", "wide_range_cases", "stability_cases")) expect_gt(length(fixture[[key]]), 0)
})

for (name in unlist(fixture$algorithms)) {
  test_that(paste("sorting extra_cases:", name), {
    sort_fn <- core_sort_function(name)
    for (case in fixture$extra_cases) {
      expect_equal(sort_fn(case$input), normalize_value(case$expected), label = sprintf("%s on '%s'", name, case$name))
    }
  })
}

for (name in unlist(fixture$wide_range_algorithms)) {
  test_that(paste("sorting wide_range_cases:", name), {
    sort_fn <- core_sort_function(name)
    for (case in fixture$wide_range_cases) {
      expect_equal(sort_fn(case$input), normalize_value(case$expected), label = sprintf("%s on '%s'", name, case$name))
    }
  })
}

for (name in unlist(fixture$stable_algorithms)) {
  test_that(paste("sorting stability_cases:", name), {
    sort_by_key <- core_sort_function(paste0(name, "_by_key"))
    for (case in fixture$stability_cases) {
      # Whole records, in order: integer keys from JSON compare equal to doubles.
      expect_equal(sort_by_key(case$records), case$expected, label = sprintf("%s_by_key on '%s'", name, case$name))
    }
  })
}
