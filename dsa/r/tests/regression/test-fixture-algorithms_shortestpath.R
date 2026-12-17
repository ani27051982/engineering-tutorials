# Regression: dsa/fixtures/regression/algorithms/shortestpath.json against
# algorithms/shortestpath: dijkstra, bellman_ford, floyd_warshall and
# astar_grid. JSON null ("no value") is NA in R. "error" in a fixture means
# the call must fail.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/shortestpath.json")

#' A fixture list with nulls -> numeric vector with NA.
core_path_vector <- function(x) vapply(x, function(v) if (is.null(v)) NA_real_ else as.numeric(v), numeric(1))

#' A fixture matrix (list of rows with nulls) -> numeric n x n matrix with NA.
core_path_matrix <- function(rows, n) {
  m <- matrix(NA_real_, n, n)
  for (i in seq_len(n)) m[i, ] <- core_path_vector(rows[[i]])
  m
}

#' Expect `call` to fail when the fixture says "error", else to be identical to `expected`.
core_expect_path_result <- function(call, expected, label) {
  if (identical(expected, "error")) {
    expect_error(force(call), class = "tutorial_error", label = label)
  } else {
    expect_identical(call, expected, label = label)  # identical(): NA must match NA exactly
  }
}

for (case in fixture$dijkstra) {
  test_that(paste("shortestpath dijkstra:", case$name), {
    expected <- if (identical(case$distances, "error")) "error" else core_path_vector(case$distances)
    core_expect_path_result(dijkstra(case$n, case$edges, case$directed, case$source), expected, case$name)
  })
}

for (case in fixture$bellman_ford) {
  test_that(paste("shortestpath bellman_ford:", case$name), {
    expected <- if (identical(case$distances, "error")) "error" else core_path_vector(case$distances)
    core_expect_path_result(bellman_ford(case$n, case$edges, case$directed, case$source), expected, case$name)
  })
}

for (case in fixture$floyd_warshall) {
  test_that(paste("shortestpath floyd_warshall:", case$name), {
    expected <- if (identical(case$expected, "error")) "error" else core_path_matrix(case$expected, case$n)
    core_expect_path_result(floyd_warshall(case$n, case$edges, case$directed), expected, case$name)
  })
}

for (case in fixture$astar) {
  test_that(paste("shortestpath astar:", case$name), {
    expected <- if (identical(case$expected, "error")) "error" else as.numeric(case$expected)
    core_expect_path_result(astar_grid(case$grid, case$start, case$goal), expected, case$name)
  })
}
