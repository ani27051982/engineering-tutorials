# Unit tests: algorithms/shortestpath/dijkstra (dijkstra)
#
# Author: Animesh Kumar Dubey

test_that("dijkstra finds shortest weighted paths and -1 for unreachable", {
  edges <- list(c(0, 1, 4), c(0, 2, 1), c(2, 1, 2), c(1, 3, 1))
  expect_equal(dijkstra(5, edges, directed = TRUE, source = 0), c(0, 3, 1, 4, -1))
})

test_that("dijkstra treats a missing weight as 1 and works undirected", {
  expect_equal(dijkstra(3, list(c(0, 1), c(1, 2)), directed = FALSE, source = 2), c(2, 1, 0))
})

test_that("dijkstra rejects negative weights and invalid sources", {
  expect_error(dijkstra(2, list(c(0, 1, -1)), directed = TRUE, source = 0), class = "tutorial_value_error")
  expect_error(dijkstra(2, list(), directed = TRUE, source = 3), class = "tutorial_index_error")
})
