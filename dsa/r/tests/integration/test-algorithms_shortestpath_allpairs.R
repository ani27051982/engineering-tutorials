# Integration: on random graphs with non-negative weights, Bellman-Ford agrees
# with Dijkstra, and row s of Floyd-Warshall agrees with both (Dijkstra's -1
# and Bellman-Ford's NA both mean "unreachable"). With negative weights but no
# negative cycle (a DAG), Bellman-Ford agrees with Floyd-Warshall. On unit
# weights, A* on a grid agrees with Dijkstra on the same grid as a graph.
#
# Author: Animesh Kumar Dubey

core_random_weighted_edges <- function(n, m, low, high) {
  lapply(seq_len(m), function(k) c(sample(0:(n - 1), 2, replace = TRUE), sample(low:high, 1)))
}

test_that("Bellman-Ford, Dijkstra and Floyd-Warshall agree on non-negative graphs", {
  set.seed(1234)
  for (trial in 1:25) {
    n <- sample(1:10, 1)
    directed <- trial %% 2 == 0
    edges <- core_random_weighted_edges(n, sample(0:20, 1), 0, 20)
    all_pairs <- floyd_warshall(n, edges, directed)
    for (s in 0:(n - 1)) {
      from_dijkstra <- dijkstra(n, edges, directed, s)
      from_dijkstra[from_dijkstra == -1] <- NA
      expect_identical(bellman_ford(n, edges, directed, s), from_dijkstra)
      expect_identical(all_pairs[s + 1, ], from_dijkstra)
    }
  }
})

test_that("Bellman-Ford agrees with Floyd-Warshall on DAGs with negative weights", {
  set.seed(77)
  for (trial in 1:20) {
    n <- sample(2:9, 1)
    # Edges only from a smaller to a larger id: acyclic, so no negative cycle.
    edges <- lapply(seq_len(sample(1:15, 1)), function(k) {
      ends <- sort(sample(0:(n - 1), 2))
      c(ends, sample(-10:10, 1))
    })
    edges <- Filter(function(e) e[1] != e[2], edges)
    all_pairs <- floyd_warshall(n, edges, directed = TRUE)
    for (s in 0:(n - 1)) expect_identical(bellman_ford(n, edges, TRUE, s), all_pairs[s + 1, ])
  }
})

test_that("A* on a grid agrees with Dijkstra on the grid's graph", {
  set.seed(8)
  for (trial in 1:10) {
    rows <- vapply(1:6, function(r) paste(sample(c(".", ".", "#"), 7, replace = TRUE), collapse = ""), "")
    cells <- do.call(rbind, strsplit(rows, ""))
    id <- function(r, c) (r - 1) * 7 + (c - 1)
    edges <- list()
    for (r in 1:6) for (c in 1:7) {
      if (cells[r, c] != ".") next
      if (r < 6 && cells[r + 1, c] == ".") edges[[length(edges) + 1]] <- c(id(r, c), id(r + 1, c))
      if (c < 7 && cells[r, c + 1] == ".") edges[[length(edges) + 1]] <- c(id(r, c), id(r, c + 1))
    }
    if (cells[1, 1] != ".") next
    dist <- dijkstra(42, edges, directed = FALSE, source = 0)
    for (goal in list(c(5, 6), c(0, 6), c(5, 0), c(3, 3))) {
      expected <- if (cells[goal[1] + 1, goal[2] + 1] == "#") -1 else dist[id(goal[1] + 1, goal[2] + 1) + 1]
      expect_equal(astar_grid(rows, c(0, 0), goal), expected)
    }
  }
})
