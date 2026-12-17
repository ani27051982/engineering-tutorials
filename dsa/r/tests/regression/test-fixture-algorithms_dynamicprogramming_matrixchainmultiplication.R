# Regression: dsa/fixtures/regression/algorithms/dynamicprogramming.json, key `matrix_chain`.
# Error cases carry "error" in both `cost` and `parenthesization`.
#
# Author: Animesh Kumar Dubey

more_matrix_chain_cases <- read_fixture("algorithms/dynamicprogramming.json")$matrix_chain

test_that("dynamicprogramming fixture has matrix_chain cases", {
  expect_gt(length(more_matrix_chain_cases), 0)
})

for (case in more_matrix_chain_cases) {
  test_that(paste("dynamicprogramming fixture: matrix_chain:", case$name), {
    if (identical(case$cost, "error")) {
      expect_identical(case$parenthesization, "error")
      expect_error(matrix_chain(case$dims), class = "tutorial_value_error")
    } else {
      result <- matrix_chain(case$dims)
      expect_identical(result$cost, as.numeric(case$cost))
      expect_identical(result$parenthesization, case$parenthesization)
    }
  })
}
