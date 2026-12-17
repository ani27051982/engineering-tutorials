# Integration: Kruskal and Prim give minimum spanning forests of the same
# total weight and size; both are acyclic and connect exactly what
# connected_components (graphtraversal) says is connected; on graphs with
# distinct weights (a unique MST) they choose the same edge set.
#
# Author: Animesh Kumar Dubey

core_forest_total <- function(edges) sum(vapply(edges, function(e) e[[3]], numeric(1)))
core_forest_set <- function(edges) {
  keys <- vapply(edges, function(e) sprintf("%d-%d:%g", min(e[1], e[2]), max(e[1], e[2]), e[3]), "")
  sort(keys)
}

test_that("Kruskal and Prim agree on total weight and edge count", {
  set.seed(4242)
  for (trial in 1:30) {
    n <- sample(0:12, 1)
    edges <- if (n == 0) list() else lapply(seq_len(sample(0:25, 1)), function(k) {
      c(sample(0:(n - 1), 2, replace = TRUE), sample(-5:9, 1))
    })
    k <- kruskal(n, edges)
    p <- prim(n, edges)
    expect_equal(core_forest_total(p), core_forest_total(k))
    expect_equal(length(p), length(k))
    # A spanning forest has n - (number of components) edges and no cycle.
    expect_equal(length(k), n - length(connected_components(n, edges)))
    expect_false(has_cycle(n, lapply(k, function(e) e[1:2]), directed = FALSE))
    expect_false(has_cycle(n, lapply(p, function(e) e[1:2]), directed = FALSE))
  }
})

test_that("with distinct weights Kruskal and Prim pick the same edges", {
  set.seed(9)
  for (trial in 1:20) {
    n <- sample(2:10, 1)
    m <- sample(1:20, 1)
    weights <- sample(1:1000, m)  # distinct, so the minimum spanning forest is unique
    edges <- lapply(seq_len(m), function(k) c(sample(0:(n - 1), 2), weights[k]))
    expect_equal(core_forest_set(prim(n, edges)), core_forest_set(kruskal(n, edges)))
  }
})
