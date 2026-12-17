# Integration 3: BFS (on the tutorial Queue), DFS (on the tutorial Stack) and
# Dijkstra (on GraphMinHeap) must agree on which vertices are reachable.
#
# Author: Animesh Kumar Dubey

#' Random edge list: m edges between random vertices of 0..n-1, weights 1..9.
random_edges <- function(n, m) {
  lapply(seq_len(m), function(k) c(sample(0:(n - 1), 2, replace = TRUE), sample(1:9, 1)))
}

test_that("BFS, DFS and Dijkstra reach the same vertex set", {
  set.seed(99)
  for (trial in 1:20) {
    directed <- trial %% 2 == 0
    edges <- random_edges(12, sample(0:18, 1))
    source <- sample(0:11, 1)
    reached_bfs <- sort(bfs(12, edges, directed, source))
    reached_dfs <- sort(dfs(12, edges, directed, source))
    reached_dijkstra <- which(dijkstra(12, edges, directed, source) != -1) - 1  # back to 0-based ids
    expect_equal(reached_bfs, reached_dfs)
    expect_equal(reached_bfs, reached_dijkstra)
    # Each traversal visits a vertex exactly once.
    expect_equal(anyDuplicated(bfs(12, edges, directed, source)), 0L)
    expect_equal(anyDuplicated(dfs(12, edges, directed, source)), 0L)
  }
})

test_that("with unit weights, Dijkstra distances match BFS layers", {
  set.seed(5)
  edges <- lapply(1:14, function(k) sample(0:9, 2))
  dist <- dijkstra(10, edges, directed = FALSE, source = 0)
  order <- bfs(10, edges, directed = FALSE, source = 0)
  # BFS visits vertices in non-decreasing distance from the source.
  expect_false(is.unsorted(dist[order + 1]))
})
