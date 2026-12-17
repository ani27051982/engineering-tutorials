# Regression: named bugs in the graph data structure (contract section 9).
#
# Author: Animesh Kumar Dubey

for (cls in list(AdjacencyListGraph, AdjacencyMatrixGraph)) {
  local({
    Graph <- cls
    test_that(paste("undirected_remove_edge_removes_both_directions:", Graph$classname), {
      g <- Graph$new(3, FALSE)
      g$add_edge(0, 2)
      g$remove_edge(2, 0)
      expect_false(g$has_edge(0, 2))
      expect_equal(g$neighbors(0), integer(0))
      expect_equal(g$degree(2), 0)
      expect_true(g$add_edge(0, 2))       # can be added again
    })

    test_that(paste("graph_rejects_parallel_edges_and_self_loops:", Graph$classname), {
      g <- Graph$new(3, TRUE)
      expect_true(g$add_edge(0, 1))
      expect_false(g$add_edge(0, 1))
      expect_error(g$add_edge(1, 1), class = "tutorial_value_error")
      expect_equal(g$edge_count(), 1)
      expect_equal(g$degree(0), 1)
    })

    test_that(paste("undirected_edges_listed_once:", Graph$classname), {
      g <- Graph$new(4, FALSE)
      g$add_edge(3, 1); g$add_edge(2, 0)
      expect_equal(g$edges(), list(c(0, 2), c(1, 3)))
      expect_equal(g$edge_count(), 2)
    })
  })
}
