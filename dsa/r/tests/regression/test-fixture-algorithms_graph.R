# Regression: dsa/fixtures/regression/algorithms/graph.json, run against the
# graph algorithm lessons on plain inputs (n, edges, directed, source):
# graphtraversal/bfs, graphtraversal/dfs, shortestpath/dijkstra and
# graphordering/topologicalsortkahn.

fixture <- read_fixture("algorithms/graph.json")

for (case in fixture$traversal) {
  test_that(paste("graph traversal fixture:", case$name), {
    expect_equal(normalize_value(bfs(case$n, case$edges, case$directed, case$source)), normalize_value(case$bfs))
    expect_equal(normalize_value(dfs(case$n, case$edges, case$directed, case$source)), normalize_value(case$dfs))
  })
}

for (case in fixture$shortest_path) {
  test_that(paste("graph shortest path fixture:", case$name), {
    expect_equal(dijkstra(case$n, case$edges, case$directed, case$source), normalize_value(case$distances))
  })
}

for (case in fixture$topological) {
  test_that(paste("graph topological fixture:", case$name), {
    expect_equal(normalize_value(topological_sort_kahn(case$n, case$edges)), normalize_value(case$order))
  })
}
