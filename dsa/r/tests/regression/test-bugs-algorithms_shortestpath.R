# Regression: named tests for shortest-path bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

path_fixture <- read_fixture("algorithms/shortestpath.json")
core_path_bug_case <- function(key, name) Filter(function(case) identical(case$name, name), path_fixture[[key]])[[1]]
core_null_to_na <- function(x) vapply(x, function(v) if (is.null(v)) NA_real_ else as.numeric(v), numeric(1))

test_that("dijkstra_distance_overflow_32_bit", {
  case <- core_path_bug_case("dijkstra", "distances above 32 bits")
  expect_equal(dijkstra(case$n, case$edges, case$directed, case$source), as.numeric(unlist(case$distances)))
})

test_that("dijkstra_accepts_negative_weights", {
  expect_error(dijkstra(3, list(c(0, 1, 2), c(1, 2, -1)), TRUE, 0), class = "tutorial_value_error")
})

test_that("bellman_ford_relaxes_from_unreachable_vertex", {
  case <- core_path_bug_case("bellman_ford", "negative cycle unreachable")
  expect_identical(bellman_ford(case$n, case$edges, case$directed, case$source), core_null_to_na(case$distances))
})

test_that("bellman_ford_single_pass", {
  case <- core_path_bug_case("bellman_ford", "edges listed backwards need several passes")
  expect_identical(bellman_ford(case$n, case$edges, case$directed, case$source), core_null_to_na(case$distances))
})

test_that("bellman_ford_undirected_negative_edge_not_reported", {
  expect_error(bellman_ford(3, list(c(0, 1, 2), c(1, 2, -1)), FALSE, 0), class = "tutorial_value_error")
})

test_that("floyd_warshall_k_loop_not_outermost", {
  for (name in c("classic directed", "undirected")) {
    case <- core_path_bug_case("floyd_warshall", name)
    expected <- t(vapply(case$expected, core_null_to_na, numeric(case$n)))
    expect_identical(floyd_warshall(case$n, case$edges, case$directed), expected, label = name)
  }
})

test_that("astar_inadmissible_heuristic_or_closed_too_early", {
  for (name in c("heuristic points into a dead end", "long corridor")) {
    case <- core_path_bug_case("astar", name)
    expect_equal(astar_grid(case$grid, case$start, case$goal), case$expected, label = name)
  }
})
