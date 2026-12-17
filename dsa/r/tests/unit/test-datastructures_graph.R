# Unit tests: datastructures/graph (AdjacencyListGraph, AdjacencyMatrixGraph)
# Both classes share one interface, so every test runs against both.
#
# Author: Animesh Kumar Dubey

for (cls in list(AdjacencyListGraph, AdjacencyMatrixGraph)) {
  local({
    Graph <- cls
    name <- Graph$classname

    test_that(paste(name, "starts with n vertices and no edges"), {
      g <- Graph$new(4, FALSE)
      expect_equal(g$vertex_count(), 4)
      expect_equal(g$edge_count(), 0)
      expect_equal(g$edges(), list())
      expect_equal(g$neighbors(2), integer(0))
      g0 <- Graph$new(0, TRUE)
      expect_equal(g0$vertex_count(), 0)
      expect_equal(g0$edges(), list())
    })

    test_that(paste(name, "undirected edges are stored both ways and counted once"), {
      g <- Graph$new(5, FALSE)
      expect_true(g$add_edge(0, 3))
      expect_false(g$add_edge(3, 0))
      expect_true(g$add_edge(0, 1))
      expect_true(g$add_edge(4, 0))
      expect_true(g$has_edge(3, 0))
      expect_equal(g$neighbors(0), c(1, 3, 4))     # ascending, whatever the insertion order
      expect_equal(g$degree(0), 3)
      expect_equal(g$in_degree(0), 3)
      expect_equal(g$edge_count(), 3)
      expect_equal(g$edges(), list(c(0, 1), c(0, 3), c(0, 4)))
      expect_true(g$remove_edge(3, 0))
      expect_false(g$has_edge(0, 3))
      expect_false(g$remove_edge(0, 3))
      expect_equal(g$edge_count(), 2)
    })

    test_that(paste(name, "directed edges have a direction"), {
      g <- Graph$new(3, TRUE)
      expect_true(g$add_edge(0, 1))
      expect_true(g$add_edge(1, 0))                # the reverse edge is a different edge
      expect_true(g$add_edge(2, 1))
      expect_false(g$has_edge(1, 2))
      expect_equal(g$degree(1), 1)
      expect_equal(g$in_degree(1), 2)
      expect_equal(g$neighbors(2), 1)
      expect_equal(g$edges(), list(c(0, 1), c(1, 0), c(2, 1)))
      expect_equal(g$edge_count(), 3)
    })

    test_that(paste(name, "rejects bad vertices and self-loops, changing nothing"), {
      g <- Graph$new(3, FALSE)
      g$add_edge(0, 1)
      expect_error(g$add_edge(0, 3), class = "tutorial_index_error")
      expect_error(g$add_edge(-1, 0), class = "tutorial_index_error")
      expect_error(g$add_edge(2, 2), class = "tutorial_value_error")
      expect_error(g$has_edge(3, 0), class = "tutorial_index_error")
      expect_error(g$remove_edge(0, 5), class = "tutorial_index_error")
      expect_error(g$neighbors(3), class = "tutorial_index_error")
      expect_error(g$degree(-1), class = "tutorial_index_error")
      expect_error(g$in_degree(9), class = "tutorial_index_error")
      expect_equal(g$edge_count(), 1)
      expect_error(Graph$new(-1, FALSE), class = "tutorial_value_error")
      expect_error(Graph$new(3, "yes"), class = "tutorial_value_error")
    })
  })
}

test_that("both representations agree on seeded random edits", {
  set.seed(4)
  for (directed in c(FALSE, TRUE)) {
    a <- AdjacencyListGraph$new(8, directed)
    b <- AdjacencyMatrixGraph$new(8, directed)
    for (step in 1:300) {
      u <- sample(0:7, 1); v <- sample(0:7, 1)
      if (u == v) next
      if (runif(1) < 0.7) expect_equal(a$add_edge(u, v), b$add_edge(u, v))
      else expect_equal(a$remove_edge(u, v), b$remove_edge(u, v))
    }
    expect_equal(a$edges(), b$edges())
    expect_equal(a$edge_count(), b$edge_count())
    for (u in 0:7) {
      expect_equal(a$neighbors(u), b$neighbors(u))
      expect_equal(a$in_degree(u), b$in_degree(u))
    }
  }
})
