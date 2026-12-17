# algorithms/shortestpath/dijkstra/dijkstra.R
#
# Dijkstra's algorithm: single-source shortest path lengths on a graph with
# non-negative edge weights.
#
# Inputs are plain values (n, edges, directed, source); the adjacency lists
# come from algorithms/graphutil/adjacency.R and the priority queue is
# GraphMinHeap from algorithms/graphutil/graph_min_heap.R.
#
# Author: Animesh Kumar Dubey

#' Shortest path lengths from `source` (Dijkstra, binary heap).
#'
#' Repeatedly finalise the closest unfinished vertex and relax its edges.
#' The heap uses LAZY DELETION: instead of decreasing a key, push a new
#' entry and skip stale ones when they come out. Weights must be
#' non-negative; a negative edge would break the "popped = final" rule.
#' O((V + E) log V) time, O(V + E) space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; a missing w means 1.
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Numeric vector of length n: distance to each vertex, -1 for an
#'   unreachable vertex; `tutorial_value_error` on a negative weight.
#' @examples
#' dijkstra(4, list(c(0, 1, 4), c(0, 2, 1), c(2, 1, 2)), directed = TRUE, source = 0)  # 0 3 1 -1
dijkstra <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)
  source <- graphutil_check_vertex(source, adj$n)
  if (any(unlist(adj$weights) < 0)) raise_value_error("dijkstra needs non-negative weights")
  dist <- rep(Inf, adj$n)
  done <- logical(adj$n)
  dist[source + 1L] <- 0
  heap <- GraphMinHeap$new()
  heap$push(0, source)
  while (!heap$is_empty()) {
    entry <- heap$pop()
    u <- entry$value
    if (done[u + 1L]) next  # stale entry: u was already finalised with a smaller distance
    done[u + 1L] <- TRUE
    nbrs <- adj$targets[[u + 1L]]
    ws <- adj$weights[[u + 1L]]
    for (k in seq_along(nbrs)) {
      v <- nbrs[k]
      candidate <- dist[u + 1L] + ws[k]
      if (candidate < dist[v + 1L]) {
        dist[v + 1L] <- candidate
        heap$push(candidate, v)
      }
    }
  }
  dist[is.infinite(dist)] <- -1
  dist
}
