# Unit tests: algorithms/backtracking/sudokusolver (sudoku_solve)
#
# Author: Animesh Kumar Dubey

more_sudoku_solved <- matrix(c(
  5, 3, 4, 6, 7, 8, 9, 1, 2,
  6, 7, 2, 1, 9, 5, 3, 4, 8,
  1, 9, 8, 3, 4, 2, 5, 6, 7,
  8, 5, 9, 7, 6, 1, 4, 2, 3,
  4, 2, 6, 8, 5, 3, 7, 9, 1,
  7, 1, 3, 9, 2, 4, 8, 5, 6,
  9, 6, 1, 5, 3, 7, 2, 8, 4,
  2, 8, 7, 4, 1, 9, 6, 3, 5,
  3, 4, 5, 2, 8, 6, 1, 7, 9), 9, 9, byrow = TRUE)

test_that("sudoku_solve fills blanks and returns a new matrix", {
  puzzle <- more_sudoku_solved
  puzzle[c(1, 12, 40, 81)] <- 0
  puzzle[5, ] <- 0
  expect_identical(sudoku_solve(puzzle), more_sudoku_solved)
  expect_equal(sum(puzzle == 0), 13)            # the input is untouched
})

test_that("sudoku_solve accepts a list of rows and an already solved grid", {
  rows <- lapply(seq_len(9), function(r) more_sudoku_solved[r, ])
  expect_identical(sudoku_solve(rows), more_sudoku_solved)
})

test_that("sudoku_solve returns the first solution in row-major, 1..9 order", {
  empty <- matrix(0, 9, 9)
  first <- sudoku_solve(empty)
  expect_identical(first[1, ], as.numeric(1:9))
  expect_true(all(apply(first, 1, function(r) all(sort(r) == 1:9))))
})

test_that("sudoku_solve rejects bad shapes, values, clashes and unsolvable grids", {
  expect_error(sudoku_solve(matrix(0, 8, 9)), class = "tutorial_value_error")
  expect_error(sudoku_solve(list(1:9)), class = "tutorial_value_error")
  bad <- more_sudoku_solved; bad[1, 1] <- 10
  expect_error(sudoku_solve(bad), class = "tutorial_value_error")
  clash <- matrix(0, 9, 9); clash[1, 1] <- 3; clash[1, 9] <- 3
  expect_error(sudoku_solve(clash), class = "tutorial_value_error")
  dead <- matrix(0, 9, 9); dead[1, 2:9] <- 1:8; dead[5, 1] <- 9
  expect_error(sudoku_solve(dead), class = "tutorial_value_error")
})
