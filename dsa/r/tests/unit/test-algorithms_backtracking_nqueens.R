# Unit tests: algorithms/backtracking/nqueens (n_queens_solutions, n_queens_count)
#
# Author: Animesh Kumar Dubey

test_that("n_queens_solutions lists 4-queens solutions in lexicographic order", {
  expect_identical(n_queens_solutions(4), list(c(1, 3, 0, 2), c(2, 0, 3, 1)))
})

test_that("n_queens handles the small boards", {
  expect_identical(n_queens_solutions(0), list(numeric(0)))
  expect_identical(n_queens_count(0), 1)
  expect_identical(n_queens_solutions(1), list(0))
  expect_identical(n_queens_solutions(2), list())
  expect_identical(n_queens_count(3), 0)
})

test_that("n_queens_count matches the known sequence", {
  expect_identical(vapply(4:8, n_queens_count, numeric(1)), c(2, 10, 4, 40, 92))
})

test_that("every n_queens solution is attack-free", {
  for (sol in n_queens_solutions(6)) {
    rows <- seq_along(sol)
    expect_equal(anyDuplicated(sol), 0L)
    expect_equal(anyDuplicated(sol + rows), 0L)
    expect_equal(anyDuplicated(sol - rows), 0L)
  }
})

test_that("n_queens rejects negative or fractional n", {
  expect_error(n_queens_count(-1), class = "tutorial_value_error")
  expect_error(n_queens_solutions(2.5), class = "tutorial_value_error")
})
