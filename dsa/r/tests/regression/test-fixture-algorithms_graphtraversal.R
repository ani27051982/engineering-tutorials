# Regression: dsa/fixtures/regression/algorithms/graphtraversal.json against
# algorithms/graphtraversal: bfs, dfs, has_cycle, connected_components,
# is_bipartite and bipartite_coloring (plain inputs n, edges, directed,
# source). "error" in a fixture means the call must fail. (This file and its
# siblings replace the old replay of algorithms/graph.json, whose cases were
# copied unchanged into the new per-category files.)
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/graphtraversal.json")

#' Fixture list of vertex ids -> numeric vector; a list of groups -> list of numeric vectors.
core_traversal_vector <- function(x) as.numeric(unlist(x))
core_traversal_groups <- function(x) lapply(x, function(group) as.numeric(unlist(group)))

#' Expect `call` to fail when the fixture says "error", else to equal `expected`.
core_expect_graph_result <- function(call, expected, label) {
  if (identical(expected, "error")) {
    expect_error(force(call), class = "tutorial_error", label = label)
  } else {
    expect_equal(call, expected, label = label)
  }
}

for (case in fixture$traversal) {
  test_that(paste("graphtraversal traversal:", case$name), {
    if (identical(case$bfs, "error")) {
      expect_error(bfs(case$n, case$edges, case$directed, case$source), class = "tutorial_error")
      expect_error(dfs(case$n, case$edges, case$directed, case$source), class = "tutorial_error")
    } else {
      expect_equal(as.numeric(bfs(case$n, case$edges, case$directed, case$source)), core_traversal_vector(case$bfs))
      expect_equal(as.numeric(dfs(case$n, case$edges, case$directed, case$source)), core_traversal_vector(case$dfs))
    }
  })
}

for (case in fixture$cycle_detection) {
  test_that(paste("graphtraversal cycle_detection:", case$name), {
    core_expect_graph_result(has_cycle(case$n, case$edges, case$directed), case$expected, case$name)
  })
}

for (case in fixture$connected_components) {
  test_that(paste("graphtraversal connected_components:", case$name), {
    expected <- if (identical(case$expected, "error")) "error" else core_traversal_groups(case$expected)
    core_expect_graph_result(core_traversal_groups(connected_components(case$n, case$edges)), expected, case$name)
  })
}

for (case in fixture$bipartite) {
  test_that(paste("graphtraversal bipartite:", case$name), {
    core_expect_graph_result(is_bipartite(case$n, case$edges), case$expected, case$name)
    coloring <- if (identical(case$coloring, "error")) "error" else core_traversal_vector(case$coloring)
    core_expect_graph_result(as.numeric(bipartite_coloring(case$n, case$edges)), coloring, case$name)
  })
}
