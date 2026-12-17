# Regression: dsa/fixtures/regression/algorithms/twopointers.json, key `three_sum`.
# The existing keys of that file are replayed by test-fixture-algorithms_twopointers.R.
#
# Author: Animesh Kumar Dubey

more_three_sum_cases <- read_fixture("algorithms/twopointers.json")$three_sum

test_that("twopointers fixture has three_sum cases", {
  expect_gt(length(more_three_sum_cases), 0)
})

for (case in more_three_sum_cases) {
  test_that(paste("twopointers fixture: three_sum:", case$name), {
    expected <- lapply(case$expected, normalize_value)
    expect_identical(three_sum(case$array, case$target), expected)
  })
}
