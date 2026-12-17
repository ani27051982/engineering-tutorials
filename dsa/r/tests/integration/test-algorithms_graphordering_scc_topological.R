# Integration: Kosaraju and Tarjan give the same strongly connected
# components; both topological sorts give valid orders exactly when the graph
# is acyclic, which matches has_cycle (graphtraversal) and "every SCC is a
# single vertex without a self-loop".
#
# Author: Animesh Kumar Dubey

core_random_directed_edges <- function(n, m) {
  if (n == 0) return(list())
  lapply(seq_len(m), function(k) sample(0:(n - 1), 2, replace = TRUE))
}

#' TRUE if `order` lists every vertex once and every edge goes forward.
core_is_topological <- function(order, n, edges) {
  if (length(order) != n || anyDuplicated(order)) return(FALSE)
  position <- integer(n)
  position[order + 1] <- seq_len(n)
  all(vapply(edges, function(e) position[e[1] + 1] < position[e[2] + 1], logical(1)))
}

test_that("Kosaraju and Tarjan give the same components", {
  set.seed(1001)
  for (trial in 1:40) {
    n <- sample(0:15, 1)
    edges <- core_random_directed_edges(n, sample(0:30, 1))
    expect_equal(tarjan(n, edges), kosaraju(n, edges))
  }
})

test_that("both topological sorts give valid orders on DAGs and agree with has_cycle", {
  set.seed(2002)
  for (trial in 1:40) {
    n <- sample(1:12, 1)
    edges <- core_random_directed_edges(n, sample(0:14, 1))
    if (trial %% 2 == 0) {
      # Make it a DAG: orient every edge from the smaller to the larger id.
      edges <- Filter(function(e) e[1] != e[2], lapply(edges, sort))
    }
    cyclic <- has_cycle(n, edges, directed = TRUE)
    kahn <- topological_sort_kahn(n, edges)
    by_dfs <- topological_sort_dfs(n, edges)
    if (cyclic) {
      expect_length(kahn, 0)
      expect_length(by_dfs, 0)
    } else {
      expect_true(core_is_topological(kahn, n, edges))
      expect_true(core_is_topological(by_dfs, n, edges))
      # Acyclic: every strongly connected component is a single vertex.
      expect_length(tarjan(n, edges), n)
    }
  }
})
