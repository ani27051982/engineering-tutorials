# Regression: named tests for graph ordering bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

ordering_fixture <- read_fixture("algorithms/graphordering.json")
core_ordering_bug_case <- function(key, name) Filter(function(case) identical(case$name, name), ordering_fixture[[key]])[[1]]
core_ordering_bug_groups <- function(x) lapply(x, function(group) as.numeric(unlist(group)))

test_that("kahn_uses_stack_instead_of_fifo_queue", {
  for (name in c("course schedule", "two sources, edge order matters")) {
    case <- core_ordering_bug_case("topological", name)
    expect_equal(as.numeric(topological_sort_kahn(case$n, case$edges)), as.numeric(unlist(case$kahn)), label = name)
  }
})

test_that("topological_dfs_forgets_to_reverse_post_order", {
  for (name in c("chain", "no edges")) {
    case <- core_ordering_bug_case("topological", name)
    expect_equal(as.numeric(topological_sort_dfs(case$n, case$edges)), as.numeric(unlist(case$dfs)), label = name)
  }
})

test_that("topological_dfs_misses_cycle_via_visited_flag_only", {
  for (name in c("cycle not reachable from 0", "self-loop is a cycle")) {
    case <- core_ordering_bug_case("topological", name)
    expect_identical(topological_sort_dfs(case$n, case$edges), integer(0), label = name)
  }
})

test_that("tarjan_low_link_uses_vertices_not_on_stack", {
  for (name in c("two cycles joined one way", "components discovered from high vertex")) {
    case <- core_ordering_bug_case("strongly_connected_components", name)
    expect_equal(core_ordering_bug_groups(tarjan(case$n, case$edges)), core_ordering_bug_groups(case$expected), label = name)
  }
})

test_that("kosaraju_second_pass_on_original_graph", {
  case <- core_ordering_bug_case("strongly_connected_components", "classic")
  expect_equal(core_ordering_bug_groups(kosaraju(case$n, case$edges)), core_ordering_bug_groups(case$expected))
})

test_that("scc_and_topological_dfs_on_10000_vertex_chain_do_not_recurse", {
  # Bug (R-specific): recursive DFS nests one call per vertex and hits R's C stack limit.
  n <- 10000
  chain <- lapply(0:(n - 2), function(u) c(u, u + 1))
  expect_equal(topological_sort_dfs(n, chain), 0:(n - 1))
  expect_length(tarjan(n, chain), n)
  expect_length(kosaraju(n, chain), n)
})
