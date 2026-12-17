# Regression: named bugs in the backtracking lessons.
#
# Author: Animesh Kumar Dubey

test_that("n_queens checks both diagonal directions", {
  # Bug: checking only one diagonal accepts attacking queens.
  expect_identical(n_queens_count(4), 2)
  expect_identical(n_queens_count(8), 92)
})

test_that("n_queens returns no partial boards for n = 2 and 3", {
  expect_identical(n_queens_solutions(2), list())
  expect_identical(n_queens_solutions(3), list())
})

test_that("sudoku_solve refuses givens that already clash", {
  clash <- matrix(0, 9, 9)
  clash[1, 1] <- 3; clash[1, 2] <- 3
  expect_error(sudoku_solve(clash), class = "tutorial_value_error")
})

test_that("sudoku_solve resets a cell to 0 when it backtracks", {
  # Bug: a stale digit left behind blocks the right digit in its row/column.
  # Solving the empty grid needs many backtracks and must still be valid.
  g <- sudoku_solve(matrix(0, 9, 9))
  ok <- function(v) all(sort(v) == 1:9)
  expect_true(all(apply(g, 1, ok)) && all(apply(g, 2, ok)))
  for (br in c(1, 4, 7)) for (bc in c(1, 4, 7)) expect_true(ok(g[br:(br + 2), bc:(bc + 2)]))
})

test_that("rat_in_maze tries U and L, not only D and R", {
  maze <- rbind(c(1, 1, 1, 1), c(0, 0, 0, 1), c(1, 1, 1, 1), c(1, 0, 0, 0), c(1, 1, 1, 1))
  expect_identical(rat_in_maze(maze), "RRRDDLLLDDRRR")
})

test_that("rat_in_maze unmarks cells on the way back", {
  # Bug: never unmarking finds only a few of the 12 paths through an open 3x3.
  expect_length(rat_in_maze(matrix(1, 3, 3)), 12)
})

test_that("subsets stores copies, and emits at every node", {
  expect_identical(subsets(c(1, 2)), list(numeric(0), 1, c(1, 2), 2))
})

test_that("permutations follow index order, not swap order", {
  # Swap-based generation yields 1 2 3, 1 3 2, 2 1 3, 2 3 1, 3 2 1, 3 1 2.
  expect_identical(permutations(c(1, 2, 3))[[5]], c(3, 1, 2))
})
