# Unit tests: algorithms/shortestpath/astar (astar_grid)
#
# Author: Animesh Kumar Dubey

test_that("astar_grid finds shortest path lengths", {
  expect_equal(astar_grid(c("...", "...", "..."), c(0, 0), c(2, 2)), 4)
  expect_equal(astar_grid(c("...", ".#.", "..."), c(0, 0), c(2, 2)), 4)
  expect_equal(astar_grid(c(".#...", ".#.#.", "...#."), c(0, 0), c(0, 4)), 8)
})

test_that("astar_grid returns 0 for start == goal and -1 without a path", {
  expect_equal(astar_grid(c(".."), c(0, 1), c(0, 1)), 0)
  expect_equal(astar_grid(c(".#."), c(0, 0), c(0, 2)), -1)
  expect_equal(astar_grid(c("#."), c(0, 0), c(0, 1)), -1)  # start on a wall
  expect_equal(astar_grid(c(".#"), c(0, 0), c(0, 1)), -1)  # goal on a wall
})

test_that("astar_grid agrees with BFS distance on random grids", {
  set.seed(31)
  for (trial in 1:15) {
    rows <- vapply(1:8, function(r) paste(sample(c(".", ".", ".", "#"), 8, replace = TRUE), collapse = ""), "")
    cells <- do.call(rbind, strsplit(rows, ""))
    # Breadth-first distances from (0, 0) as the reference.
    dist <- matrix(-1, 8, 8)
    if (cells[1, 1] == ".") {
      dist[1, 1] <- 0
      queue <- list(c(1, 1))
      while (length(queue) > 0) {
        p <- queue[[1]]; queue <- queue[-1]
        for (m in list(c(-1, 0), c(1, 0), c(0, -1), c(0, 1))) {
          q <- p + m
          if (all(q >= 1) && all(q <= 8) && cells[q[1], q[2]] == "." && dist[q[1], q[2]] == -1) {
            dist[q[1], q[2]] <- dist[p[1], p[2]] + 1
            queue[[length(queue) + 1]] <- q
          }
        }
      }
    }
    goal <- sample(0:7, 2, replace = TRUE)
    expected <- if (cells[goal[1] + 1, goal[2] + 1] == "#") -1 else dist[goal[1] + 1, goal[2] + 1]
    expect_equal(astar_grid(rows, c(0, 0), goal), expected)
  }
})

test_that("astar_grid rejects positions outside the grid and malformed grids", {
  expect_error(astar_grid(c("..", ".."), c(2, 0), c(0, 0)), class = "tutorial_index_error")
  expect_error(astar_grid(c("..", ".."), c(0, 0), c(0, -1)), class = "tutorial_index_error")
  expect_error(astar_grid(character(0), c(0, 0), c(0, 0)), class = "tutorial_value_error")
  expect_error(astar_grid(c("..", "."), c(0, 0), c(0, 0)), class = "tutorial_value_error")
  expect_error(astar_grid(c(".x"), c(0, 0), c(0, 0)), class = "tutorial_value_error")
})
