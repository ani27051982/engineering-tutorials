# Integration 3: BFS (on the tutorial Queue), DFS (on the tutorial Stack) and
# Dijkstra (on MinHeap) must agree on which vertices are reachable.

random_graph <- function(n, m, directed) {
  g <- Graph$new(n, directed = directed)
  for (k in seq_len(m)) {
    uv <- sample(0:(n - 1), 2, replace = TRUE)
    g$add_edge(uv[1], uv[2], sample(1:9, 1))
  }
  g
}

test_that("BFS, DFS and Dijkstra reach the same vertex set", {
  set.seed(99)
  for (trial in 1:20) {
    directed <- trial %% 2 == 0
    g <- random_graph(12, sample(0:18, 1), directed)
    source <- sample(0:11, 1)
    reached_bfs <- sort(g$bfs(source))
    reached_dfs <- sort(g$dfs(source))
    reached_dijkstra <- which(g$dijkstra(source) != -1) - 1  # back to 0-based ids
    expect_equal(reached_bfs, reached_dfs)
    expect_equal(reached_bfs, reached_dijkstra)
    # Each traversal visits a vertex exactly once.
    expect_equal(anyDuplicated(g$bfs(source)), 0L)
    expect_equal(anyDuplicated(g$dfs(source)), 0L)
  }
})

test_that("with unit weights, Dijkstra distances match BFS layers", {
  set.seed(5)
  g <- Graph$new(10)
  for (k in 1:14) {
    uv <- sample(0:9, 2)
    g$add_edge(uv[1], uv[2])
  }
  dist <- g$dijkstra(0)
  order <- g$bfs(0)
  # BFS visits vertices in non-decreasing distance from the source.
  expect_false(is.unsorted(dist[order + 1]))
})
