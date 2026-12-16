# Unit tests: algorithms/graph (Graph, MinHeap)

test_that("MinHeap pops keys in ascending order", {
  h <- MinHeap$new()
  for (k in c(5, 1, 4, 1, 3)) h$push(k, paste0("v", k))
  expect_equal(h$size(), 5)
  expect_equal(h$peek()$key, 1)
  keys <- c()
  while (!h$is_empty()) keys <- c(keys, h$pop()$key)
  expect_equal(keys, c(1, 1, 3, 4, 5))
  expect_error(h$pop(), class = "tutorial_empty_error")
})

test_that("undirected edges appear in both adjacency lists in insertion order", {
  g <- Graph$new(3)
  g$add_edge(0, 2); g$add_edge(0, 1)
  expect_equal(g$neighbors(0), c(2, 1))
  expect_equal(g$neighbors(1), 0)
  expect_equal(g$neighbors(2), 0)
})

test_that("directed edges appear only in the source list", {
  g <- Graph$new(2, directed = TRUE)
  g$add_edge(0, 1)
  expect_equal(g$neighbors(0), 1)
  expect_equal(g$neighbors(1), integer(0))
})

test_that("bfs and dfs visit in the documented order", {
  g <- Graph$new(6)
  for (e in list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))) g$add_edge(e[1], e[2])
  expect_equal(g$bfs(0), c(0, 1, 2, 3, 4, 5))
  expect_equal(g$dfs(0), c(0, 1, 3, 4, 2, 5))
})

test_that("traversals only reach the source's component", {
  g <- Graph$new(4)
  g$add_edge(0, 1)
  expect_equal(g$bfs(2), 2)
  expect_equal(sort(g$dfs(1)), c(0, 1))
})

test_that("dijkstra finds shortest weighted paths and -1 for unreachable", {
  g <- Graph$new(5, directed = TRUE)
  g$add_edge(0, 1, 4); g$add_edge(0, 2, 1); g$add_edge(2, 1, 2); g$add_edge(1, 3, 1)
  expect_equal(g$dijkstra(0), c(0, 3, 1, 4, -1))
})

test_that("dijkstra rejects negative weights", {
  g <- Graph$new(2, directed = TRUE)
  g$add_edge(0, 1, -1)
  expect_error(g$dijkstra(0), class = "tutorial_value_error")
})

test_that("topological_sort uses Kahn's algorithm and returns empty on a cycle", {
  g <- Graph$new(4, directed = TRUE)
  g$add_edge(2, 0); g$add_edge(0, 1); g$add_edge(3, 1)
  expect_equal(g$topological_sort(), c(2, 3, 0, 1))
  g$add_edge(1, 2)  # creates the cycle 2 -> 0 -> 1 -> 2
  expect_equal(g$topological_sort(), integer(0))
  expect_error(Graph$new(2)$topological_sort(), class = "tutorial_value_error")
})

test_that("invalid vertices and sizes are rejected", {
  g <- Graph$new(2)
  expect_error(g$add_edge(0, 2), class = "tutorial_index_error")
  expect_error(g$bfs(-1), class = "tutorial_index_error")
  expect_error(Graph$new(-1), class = "tutorial_value_error")
})
