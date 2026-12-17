# Regression: dsa/fixtures/regression/algorithms/minimumspanningtree.json
# ("mst") against algorithms/minimumspanningtree: kruskal and prim.
#   * kruskal: total, count, and the exact edge list (order and orientation)
#   * prim: total and count always; the normalised edge set when the MST is
#     unique (heap tie-breaks may legitimately pick another forest otherwise);
#     the chosen edges never form a cycle
# For an invalid graph every result field is "error" and both must fail.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/minimumspanningtree.json")

core_mst_edges <- function(edges) lapply(edges, function(e) as.numeric(unlist(e)))
core_mst_total <- function(edges) sum(vapply(edges, function(e) e[[3]], numeric(1)))

#' Each edge as c(min(u, v), max(u, v), w), list sorted lexicographically.
core_mst_normalise <- function(edges) {
  rows <- lapply(edges, function(e) c(min(e[1], e[2]), max(e[1], e[2]), e[3]))
  if (length(rows) == 0L) return(list())
  keys <- do.call(rbind, rows)
  rows[order(keys[, 1], keys[, 2], keys[, 3])]
}

for (case in fixture$mst) {
  test_that(paste("minimumspanningtree mst:", case$name), {
    if (identical(case$kruskal_edges, "error")) {
      expect_error(kruskal(case$n, case$edges), class = "tutorial_error")
      expect_error(prim(case$n, case$edges), class = "tutorial_error")
    } else {
      k <- kruskal(case$n, case$edges)
      expect_equal(core_mst_edges(k), core_mst_edges(case$kruskal_edges))
      expect_equal(core_mst_total(k), case$total_weight)
      expect_length(k, case$edge_count)

      p <- prim(case$n, case$edges)
      expect_equal(core_mst_total(p), case$total_weight)
      expect_length(p, case$edge_count)
      if (isTRUE(case$mst_unique)) {
        expect_equal(core_mst_normalise(p), core_mst_edges(case$normalised_edges))
      }
      # n - 1 ... edges chosen as a forest: no chosen edge closes a cycle.
      expect_false(has_cycle(case$n, lapply(p, function(e) e[1:2]), directed = FALSE))
    }
  })
}
