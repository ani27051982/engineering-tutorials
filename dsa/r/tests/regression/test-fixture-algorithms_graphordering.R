# Regression: dsa/fixtures/regression/algorithms/graphordering.json against
# algorithms/graphordering: topological_sort_kahn and topological_sort_dfs
# ("topological": fields kahn and dfs), kosaraju and tarjan
# ("strongly_connected_components", compared after normalisation, which both
# functions already produce). "error" in a fixture means the call must fail.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/graphordering.json")

core_ordering_groups <- function(x) lapply(x, function(group) as.numeric(unlist(group)))

for (case in fixture$topological) {
  test_that(paste("graphordering topological:", case$name), {
    if (identical(case$kahn, "error")) {
      expect_error(topological_sort_kahn(case$n, case$edges), class = "tutorial_error")
      expect_error(topological_sort_dfs(case$n, case$edges), class = "tutorial_error")
    } else {
      expect_equal(as.numeric(topological_sort_kahn(case$n, case$edges)), as.numeric(unlist(case$kahn)))
      expect_equal(as.numeric(topological_sort_dfs(case$n, case$edges)), as.numeric(unlist(case$dfs)))
    }
  })
}

for (case in fixture$strongly_connected_components) {
  test_that(paste("graphordering strongly_connected_components:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(kosaraju(case$n, case$edges), class = "tutorial_error")
      expect_error(tarjan(case$n, case$edges), class = "tutorial_error")
    } else {
      expected <- core_ordering_groups(case$expected)
      expect_equal(core_ordering_groups(kosaraju(case$n, case$edges)), expected)
      expect_equal(core_ordering_groups(tarjan(case$n, case$edges)), expected)
    }
  })
}
