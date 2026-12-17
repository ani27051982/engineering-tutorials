# Regression: dsa/fixtures/regression/algorithms/dynamicprogramming.json, key `edit_distance`.
#
# Author: Animesh Kumar Dubey

more_edit_distance_cases <- read_fixture("algorithms/dynamicprogramming.json")$edit_distance

test_that("dynamicprogramming fixture has edit_distance cases", {
  expect_gt(length(more_edit_distance_cases), 0)
})

for (case in more_edit_distance_cases) {
  test_that(sprintf("dynamicprogramming fixture: edit_distance('%s', '%s')", case$a, case$b), {
    expect_identical(edit_distance(case$a, case$b), as.numeric(case$expected))
  })
}
