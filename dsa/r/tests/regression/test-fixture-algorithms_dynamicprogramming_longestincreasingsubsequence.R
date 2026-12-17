# Regression: dsa/fixtures/regression/algorithms/dynamicprogramming.json, key `lis`
# (lis_length and lis_sequence). The existing keys of that file are replayed
# by test-fixture-algorithms_dynamicprogramming.R.
#
# Author: Animesh Kumar Dubey

more_lis_cases <- read_fixture("algorithms/dynamicprogramming.json")$lis

test_that("dynamicprogramming fixture has lis cases", {
  expect_gt(length(more_lis_cases), 0)
})

for (case in more_lis_cases) {
  test_that(paste("dynamicprogramming fixture: lis:", case$name), {
    expect_identical(lis_length(case$array), as.numeric(case$length))
    expect_identical(lis_sequence(case$array), normalize_value(case$sequence))
  })
}
