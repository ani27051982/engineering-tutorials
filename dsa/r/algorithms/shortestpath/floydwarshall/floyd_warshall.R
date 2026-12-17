# algorithms/shortestpath/floydwarshall/floyd_warshall.R
#
# Floyd-Warshall: shortest path lengths between ALL pairs of vertices, by
# allowing the intermediate vertices 0, 1, ..., n-1 one at a time.
#
# Inputs are plain values (n, edges, directed); the edge list is validated by
# algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' All-pairs shortest path lengths (Floyd-Warshall).
#'
#' Start with `d[i, i] = 0`, `d[u, v] = ` the cheapest edge u -> v (both
#' directions for an undirected edge; parallel edges keep the cheapest, a
#' positive self-loop never beats 0, a negative one makes `d[u, u] < 0`), and
#' `NA` ("infinity") elsewhere. Invariant after step k: `d[i, j]` is the
#' shortest path from i to j whose intermediate vertices are all in
#' {0..k}; step k only asks "is going through k shorter?". That is why k
#' MUST be the outermost loop. Afterwards a negative diagonal entry means a
#' negative cycle somewhere, and the whole call fails (one simple rule, even
#' for pairs the cycle cannot affect).
#' O(V^3) time, O(V^2) space. Weights may be negative.
#'
#' R note: the inner loop over j is written as one vectorised step over a
#' whole row (`pmin`), which is the idiomatic and much faster R form of the
#' same three nested loops; row k does not change during step k (d[k, k] = 0
#' unless there is a negative cycle, which is reported anyway).
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; a missing w means 1.
#' @param directed TRUE for one-way edges.
#' @return An n x n numeric matrix, `[i + 1, j + 1]` = distance from i to j
#'   (`NA` = unreachable); `tutorial_value_error` on a negative cycle,
#'   `tutorial_error` for an invalid graph.
#' @examples
#' floyd_warshall(3, list(c(0, 1, 2), c(1, 2, 3)), directed = TRUE)
#' #      [,1] [,2] [,3]
#' # [1,]    0    2    5
#' # [2,]   NA    0    3
#' # [3,]   NA   NA    0
floyd_warshall <- function(n, edges, directed) {
  adj <- graphutil_adjacency(n, edges, directed)  # validates n, edges, directed
  n <- adj$n
  d <- matrix(Inf, n, n)  # Inf while computing; turned into NA at the end
  diag(d) <- 0
  for (edge in edges) {
    e <- unlist(edge)
    u <- e[[1]] + 1L; v <- e[[2]] + 1L
    w <- if (length(e) == 3L) e[[3]] else 1
    d[u, v] <- min(d[u, v], w)
    if (!directed) d[v, u] <- min(d[v, u], w)
  }
  for (k in seq_len(n)) {
    for (i in seq_len(n)) {
      if (is.infinite(d[i, k])) next  # nothing goes from i through k
      d[i, ] <- pmin(d[i, ], d[i, k] + d[k, ])  # Inf + x stays Inf: "unreachable"
    }
  }
  if (n > 0L && any(diag(d) < 0)) raise_value_error("floyd_warshall: the graph has a negative cycle")
  d[is.infinite(d)] <- NA
  d
}
