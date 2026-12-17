# Integration (DS): the graph data structure, the disjoint set and the bfs
# algorithm lesson agree on connectivity. Edges are added to an
# AdjacencyListGraph and unioned in a DisjointSet; the DisjointSet groups
# must equal the vertex sets that bfs() reaches from each vertex, using the
# graph's own edges() as bfs input.
#
# Author: Animesh Kumar Dubey

test_that("disjoint-set groups equal BFS components of the same undirected graph", {
  set.seed(601)
  for (trial in 1:10) {
    n <- sample(1:25, 1)
    g <- AdjacencyListGraph$new(n, FALSE)
    ds <- DisjointSet$new(n)
    for (k in seq_len(sample(0:30, 1))) {
      u <- sample(0:(n - 1), 1); v <- sample(0:(n - 1), 1)
      if (u == v) next
      if (g$add_edge(u, v)) ds$union(u, v)
    }
    edges <- g$edges()
    for (s in 0:(n - 1)) {
      reached <- sort(as.numeric(bfs(n, edges, directed = FALSE, source = s)))
      same_group <- Filter(function(grp) s %in% grp, ds$groups())[[1]]
      expect_equal(reached, as.numeric(same_group))
      expect_equal(ds$size_of(s), length(reached))
    }
    expect_equal(ds$count(), length(ds$groups()))
  }
})

test_that("both graph representations feed bfs the same edges", {
  set.seed(602)
  a <- AdjacencyListGraph$new(12, TRUE)
  b <- AdjacencyMatrixGraph$new(12, TRUE)
  for (k in 1:40) {
    u <- sample(0:11, 1); v <- sample(0:11, 1)
    if (u != v) { a$add_edge(u, v); b$add_edge(u, v) }
  }
  expect_equal(a$edges(), b$edges())
  for (s in 0:11) {
    expect_equal(bfs(12, a$edges(), directed = TRUE, source = s),
                 bfs(12, b$edges(), directed = TRUE, source = s))
  }
})
