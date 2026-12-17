# Regression: named tests for graph traversal bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

traversal_fixture <- read_fixture("algorithms/graphtraversal.json")
core_traversal_bug_case <- function(key, name) Filter(function(case) identical(case$name, name), traversal_fixture[[key]])[[1]]

test_that("bfs_marks_seen_on_dequeue", {
  # Bug: marking when dequeued enqueues a vertex once per incoming edge.
  for (name in c("undirected cycle", "self-loop and parallel edges")) {
    case <- core_traversal_bug_case("traversal", name)
    expect_equal(as.numeric(bfs(case$n, case$edges, case$directed, case$source)), as.numeric(unlist(case$bfs)), label = name)
  }
})

test_that("iterative_dfs_visits_neighbours_in_reverse", {
  for (name in c("dfs goes deep before wide", "directed: edge order decides")) {
    case <- core_traversal_bug_case("traversal", name)
    expect_equal(as.numeric(dfs(case$n, case$edges, case$directed, case$source)), as.numeric(unlist(case$dfs)), label = name)
  }
})

test_that("undirected_cycle_check_counts_parent_edge", {
  expect_false(has_cycle(2, list(c(0, 1)), directed = FALSE))
})

test_that("undirected_cycle_check_skips_parallel_edge", {
  expect_true(has_cycle(2, list(c(0, 1), c(0, 1)), directed = FALSE))
})

test_that("directed_cycle_check_uses_visited_not_on_stack", {
  expect_false(has_cycle(4, list(c(0, 1), c(0, 2), c(1, 3), c(2, 3)), directed = TRUE))
  case <- core_traversal_bug_case("cycle_detection", "directed cross edge to finished vertex")
  expect_equal(has_cycle(case$n, case$edges, case$directed), case$expected)
})

test_that("cycle_check_only_from_vertex_zero", {
  for (name in c("directed cycle not reachable from 0", "undirected cycle in second component")) {
    case <- core_traversal_bug_case("cycle_detection", name)
    expect_true(has_cycle(case$n, case$edges, case$directed), label = name)
  }
})

test_that("bipartite_check_ignores_other_components", {
  case <- core_traversal_bug_case("bipartite", "odd cycle in second component")
  expect_false(is_bipartite(case$n, case$edges))
  expect_identical(bipartite_coloring(case$n, case$edges), integer(0))
})

test_that("cycle_check_and_components_on_10000_vertex_path_do_not_recurse", {
  # Bug (R-specific): a recursive DFS nests one call per vertex and hits R's C stack limit.
  n <- 10000
  path <- lapply(0:(n - 2), function(u) c(u, u + 1))
  expect_false(has_cycle(n, path, directed = TRUE))
  expect_false(has_cycle(n, path, directed = FALSE))
  expect_length(connected_components(n, path), 1)
})
