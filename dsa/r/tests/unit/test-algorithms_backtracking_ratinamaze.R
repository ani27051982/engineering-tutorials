# Unit tests: algorithms/backtracking/ratinamaze (rat_in_maze)
#
# Author: Animesh Kumar Dubey

test_that("rat_in_maze finds every path, sorted", {
  maze <- list(c(1, 0, 0, 0), c(1, 1, 0, 1), c(1, 1, 0, 0), c(0, 1, 1, 1))
  expect_identical(rat_in_maze(maze), c("DDRDRR", "DRDDRR"))
  expect_length(rat_in_maze(matrix(1, 3, 3)), 12)
})

test_that("rat_in_maze uses all four moves on a winding rectangle", {
  maze <- rbind(c(1, 1, 1, 1), c(0, 0, 0, 1), c(1, 1, 1, 1), c(1, 0, 0, 0), c(1, 1, 1, 1))
  expect_identical(rat_in_maze(maze), "RRRDDLLLDDRRR")
})

test_that("rat_in_maze handles blocked ends and the 1x1 grid", {
  expect_identical(rat_in_maze(list(c(0, 1), c(1, 1))), character(0))
  expect_identical(rat_in_maze(list(c(1, 1), c(1, 0))), character(0))
  expect_identical(rat_in_maze(list(1)), "")
  expect_identical(rat_in_maze(list(0)), character(0))
  expect_identical(rat_in_maze(rbind(c(1, 1, 0), c(0, 0, 1), c(1, 1, 1))), character(0))
})

test_that("rat_in_maze rejects empty, ragged and non-0/1 grids", {
  expect_error(rat_in_maze(list()), class = "tutorial_value_error")
  expect_error(rat_in_maze(list(list())), class = "tutorial_value_error")
  expect_error(rat_in_maze(list(c(1, 1), 1)), class = "tutorial_value_error")
  expect_error(rat_in_maze(list(c(1, 2), c(1, 1))), class = "tutorial_value_error")
  expect_error(rat_in_maze(matrix(1, 0, 3)), class = "tutorial_value_error")
})
