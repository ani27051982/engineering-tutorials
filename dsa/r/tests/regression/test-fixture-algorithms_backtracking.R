# Regression: dsa/fixtures/regression/algorithms/backtracking.json
# (n_queens, sudoku, permutations, subsets, rat_in_maze).
#
# Author: Animesh Kumar Dubey

more_backtracking_fixture <- read_fixture("algorithms/backtracking.json")

#' A fixture list of lists as a list of numeric vectors (`[[]]` -> list(numeric(0))).
more_backtracking_vectors <- function(x) lapply(x, normalize_value)

#' A fixture grid (list of rows) as a numeric matrix.
more_backtracking_matrix <- function(rows) do.call(rbind, lapply(rows, normalize_value))

test_that("backtracking fixture has every key", {
  for (key in c("n_queens", "sudoku", "permutations", "subsets", "rat_in_maze")) {
    expect_gt(length(more_backtracking_fixture[[key]]), 0, label = key)
  }
})

for (case in more_backtracking_fixture$n_queens) {
  test_that(paste("backtracking fixture: n_queens n =", case$n), {
    if (identical(case$count, "error")) {
      expect_error(n_queens_count(case$n), class = "tutorial_value_error")
      expect_error(n_queens_solutions(case$n), class = "tutorial_value_error")
    } else {
      expect_identical(n_queens_count(case$n), as.numeric(case$count))
      if (!is.null(case$solutions)) {   # present only for n <= 6
        expect_identical(n_queens_solutions(case$n), more_backtracking_vectors(case$solutions))
      }
    }
  })
}

for (case in more_backtracking_fixture$sudoku) {
  test_that(paste("backtracking fixture: sudoku:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(sudoku_solve(case$grid), class = "tutorial_value_error")
    } else {
      expect_identical(sudoku_solve(case$grid), more_backtracking_matrix(case$expected))
    }
  })
}

for (case in more_backtracking_fixture$permutations) {
  test_that(paste("backtracking fixture: permutations:", case$name), {
    expect_identical(permutations(case$items), more_backtracking_vectors(case$expected))
  })
}

for (case in more_backtracking_fixture$subsets) {
  test_that(paste("backtracking fixture: subsets:", case$name), {
    expect_identical(subsets(case$items), more_backtracking_vectors(case$expected))
  })
}

for (case in more_backtracking_fixture$rat_in_maze) {
  test_that(paste("backtracking fixture: rat_in_maze:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(rat_in_maze(case$grid), class = "tutorial_value_error")
    } else {
      expect_identical(rat_in_maze(case$grid), as.character(unlist(case$expected)))
    }
  })
}
