# Regression: ../fixtures/regression/graph.json (BFS, DFS, Dijkstra, Kahn).

fixture <- read_fixture("graph")

for (case in fixture$traversal) {
  test_that(paste("graph traversal fixture:", case$name), {
    g <- graph_from_edges(case$n, case$directed, case$edges)
    expect_equal(normalize_value(g$bfs(case$source)), normalize_value(case$bfs))
    expect_equal(normalize_value(g$dfs(case$source)), normalize_value(case$dfs))
  })
}

for (case in fixture$shortest_path) {
  test_that(paste("graph shortest path fixture:", case$name), {
    g <- graph_from_edges(case$n, case$directed, case$edges)
    expect_equal(g$dijkstra(case$source), normalize_value(case$distances))
  })
}

for (case in fixture$topological) {
  test_that(paste("graph topological fixture:", case$name), {
    g <- graph_from_edges(case$n, TRUE, case$edges)
    expect_equal(normalize_value(g$topological_sort()), normalize_value(case$order))
  })
}
