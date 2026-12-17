# algorithms/shortestpath/bellmanford/bellman_ford.R
#
# Bellman-Ford: single-source shortest path lengths when edge weights may be
# negative, with detection of negative cycles reachable from the source.
#
# Inputs are plain values (n, edges, directed, source); the edge list is
# validated by algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Shortest path lengths from `source`, negative weights allowed (Bellman-Ford).
#'
#' Turn the edges into arcs u -> v (an undirected edge gives u -> v AND
#' v -> u, so a negative undirected edge is itself a negative cycle u-v-u).
#' A shortest path without cycles has at most n - 1 edges, and after round r
#' of relaxing EVERY arc every distance is at most the best path with r edges,
#' so n - 1 rounds suffice (we stop early when a round changes nothing). Arcs
#' leaving a still-unreachable vertex are skipped: "infinity + negative
#' weight" must not look like an improvement. If one more round can still
#' improve a distance, some negative cycle is reachable from the source and
#' shortest paths are undefined: error. A negative cycle the source cannot
#' reach is ignored (its vertices simply stay unreachable).
#' O(V * E) time, O(V + E) space.
#'
#' Unreachable vertices are `NA`, not -1: with negative weights -1 is a real
#' distance.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; a missing w means 1.
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Numeric vector of length n (`NA` = unreachable);
#'   `tutorial_value_error` when a negative cycle is reachable,
#'   `tutorial_error` for an invalid graph.
#' @examples
#' bellman_ford(4, list(c(0, 1, 4), c(0, 2, 5), c(1, 2, -3), c(2, 3, 2)), TRUE, 0)  # 0 4 1 3
bellman_ford <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)  # validates n, edges, directed
  source <- graphutil_check_vertex(source, adj$n)
  # Arcs in edge order (both directions for an undirected edge).
  from <- integer(0); to <- integer(0); weight <- numeric(0)
  for (edge in edges) {
    e <- unlist(edge)
    w <- if (length(e) == 3L) e[[3]] else 1
    from <- c(from, e[[1]]); to <- c(to, e[[2]]); weight <- c(weight, w)
    if (!directed) { from <- c(from, e[[2]]); to <- c(to, e[[1]]); weight <- c(weight, w) }
  }
  dist <- rep(NA_real_, adj$n)
  dist[source + 1L] <- 0
  # One round of relaxation; returns TRUE if any distance improved.
  relax_all <- function() {
    changed <- FALSE
    for (k in seq_along(from)) {
      du <- dist[from[k] + 1L]
      if (is.na(du)) next  # never relax out of an unreachable vertex
      candidate <- du + weight[k]
      dv <- dist[to[k] + 1L]
      if (is.na(dv) || candidate < dv) {
        dist[to[k] + 1L] <<- candidate
        changed <- TRUE
      }
    }
    changed
  }
  for (round in seq_len(max(adj$n - 1L, 0L))) {
    if (!relax_all()) break  # nothing changed: distances are final
  }
  if (relax_all()) raise_value_error("bellman_ford: a negative cycle is reachable from the source")
  dist
}
